package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for P-1OB/P-1OC (Row 2 full model fit at 100% context),
 * P-1OD/P-1OF (Goal Mode status strip + edge handle beacon), and P-1OE (ProjectHub pre-warm keep-alive).
 */
class TopBarGoalAndHubPrewarmTest {

    private fun readMainSource(relPath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun topBarSecondRowTightensSpacingAndStepsModelFontAt100PctContext() {
        assertEquals(2.5f, ChatTopBarMetrics.SECOND_ROW_GLASS_SPACING_DP, 0.001f)
        assertEquals(4f, ChatTopBarMetrics.SECOND_ROW_PAPER_SPACING_DP, 0.001f)
        assertEquals(10f, ChatTopBarMetrics.SECOND_ROW_PAPER_HORIZONTAL_PADDING_DP, 0.001f)
        assertEquals(24f, ChatTopBarMetrics.SECOND_ROW_PERMISSION_BUTTON_WIDTH_DP, 0.001f)

        // 17-char "Gemini 4 Neon · 高" must step to 10.5sp when shield + subagents + 100% danger / active subagents appear
        val model17 = "Gemini 4 Neon · 高"
        assertEquals(17, model17.length)
        assertEquals(
            10.5f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = true,
                ctxLabelLength = "100%".length,
                activeSubagents = 1
            ),
            0.001f
        )
        assertEquals(
            10.5f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = false,
                ctxLabelLength = "62%".length,
                activeSubagents = 1
            ),
            0.001f
        )
        // Calm uncrowded row stays at 11sp
        assertEquals(
            11f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = false,
                ctxElevated = false,
                ctxLabelLength = "45%".length,
                activeSubagents = 0
            ),
            0.001f
        )
        // Short model name stays at 11sp even when crowded
        assertEquals(
            11f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = "GPT-5 · 高",
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = true,
                ctxLabelLength = "100%".length,
                activeSubagents = 2
            ),
            0.001f
        )

        // Context pill horizontal padding stays tight
        assertEquals(5f, ChatTopBarMetrics.resolveGlassContextPillHorizontalPaddingDp(ctxElevated = true, ctxHasData = true), 0.001f)
        assertEquals(4f, ChatTopBarMetrics.resolveGlassContextPillHorizontalPaddingDp(ctxElevated = false, ctxHasData = true), 0.001f)
        assertEquals(6f, ChatTopBarMetrics.resolveGlassContextPillHorizontalPaddingDp(ctxElevated = false, ctxHasData = false), 0.001f)

        // Subagent non-icon-only header padding tightened while preserving icon-only contract
        assertEquals(6f, SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(hasActiveEmphasis = true, isIconOnly = true, paper = false), 0.001f)
        assertEquals(4.5f, SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(hasActiveEmphasis = true, isIconOnly = false, paper = false), 0.001f)
        assertEquals(3.5f, SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(hasActiveEmphasis = false, isIconOnly = false, paper = false), 0.001f)
        assertEquals(3.5f, SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(hasActiveEmphasis = true, isIconOnly = false, paper = true), 0.001f)
    }

    @Test
    fun goalModeReceiptAndEdgeHandleVisualSpecsSupportBothSkinsWithZeroPaperGlassProbe() {
        val goalIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "goal",
            body = JSONObject().put("operationId", "op-goal-1")
        )
        val compactIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "compact",
            body = JSONObject().put("operationId", "op-compact-1")
        )
        val activeGoalReceipt = SlashReceipt(goalIntent, "running", SlashReceipt.Mode.ACCEPTED, accepted = true)
        val busyGoalReceipt = SlashReceipt(goalIntent, "submitting", SlashReceipt.Mode.BUSY)
        val completedGoalReceipt = SlashReceipt(goalIntent, "done", SlashReceipt.Mode.COMPLETED)
        val compactReceipt = SlashReceipt(compactIntent, "running", SlashReceipt.Mode.ACCEPTED, accepted = true)

        assertTrue(isGoalModeActiveReceipt(activeGoalReceipt))
        assertTrue(isGoalModeActiveReceipt(busyGoalReceipt))
        assertFalse(isGoalModeActiveReceipt(completedGoalReceipt))
        assertFalse(isGoalModeActiveReceipt(compactReceipt))

        // Session Goal Mode reactivity: either active /goal receipt OR running runProgress.goal
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s1",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = listOf(listOf(activeGoalReceipt))
            )
        )
        assertFalse(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:other",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = listOf(listOf(activeGoalReceipt))
            )
        )
        val runningGoalProgress = RunProgressModels.RunProgressSnapshot(
            status = "running",
            goal = RunProgressModels.RunGoal(title = "Finish release checks", mode = "long_goal")
        )
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s2",
                chatStatus = "running",
                sessionStatus = "running",
                runProgress = runningGoalProgress,
                receiptGroups = emptyList()
            )
        )
        assertFalse(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s2",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = runningGoalProgress.copy(
                    status = "completed",
                    goal = runningGoalProgress.goal?.copy(status = "completed")
                ),
                receiptGroups = emptyList()
            )
        )

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    // Liquid Glass Goal Mode handle spec (P-1PY): subtle warm amber-gold core filament, zero crowded dot/halo
                    val glassGoal = resolveEdgeHandleVisualSpec(
                        night = night,
                        palette = palette,
                        paper = false,
                        active = false,
                        goalModeActive = true
                    )
                    val expectedAmber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
                    assertEquals(GlassMaterialTier.FLOATING_GEM, glassGoal.glassTier)
                    assertTrue(glassGoal.goalModeActive)
                    assertEquals(Color.Transparent, glassGoal.goalBeaconColor)
                    assertNull("Refined edge handle must not paint heavy halo over slim handle", glassGoal.goalBeaconHaloColor)
                    assertEquals(expectedAmber.red, glassGoal.coreBarColor.red, 0.001f)
                    assertEquals(expectedAmber.green, glassGoal.coreBarColor.green, 0.001f)
                    assertEquals(expectedAmber.blue, glassGoal.coreBarColor.blue, 0.001f)

                    // Paper Journal Goal Mode handle spec (P-1PY): crisp vermilion margin filament, 0 glass / 0 dot / 0 halo
                    val paperGoal = resolveEdgeHandleVisualSpec(
                        night = night,
                        palette = palette,
                        paper = true,
                        active = false,
                        goalModeActive = true
                    )
                    assertNull("Paper Goal Mode handle must never bind a GlassMaterialTier", paperGoal.glassTier)
                    assertNull("Paper Goal Mode handle must never emit a neon halo", paperGoal.goalBeaconHaloColor)
                    assertTrue(paperGoal.goalModeActive)
                    assertEquals(Color.Transparent, paperGoal.goalBeaconColor)
                    assertEquals(Color.Transparent, paperGoal.goalBeaconRingColor)
                    assertEquals(JournalPaper.margin(night).red, paperGoal.coreBarColor.red, 0.001f)

                    // GoalModeStatusStrip specs in both skins
                    val glassStrip = resolveGoalModeStripVisualSpec(paper = false, night = night, palette = palette)
                    assertEquals(expectedAmber, glassStrip.beaconColor)

                    val paperStrip = resolveGoalModeStripVisualSpec(paper = true, night = night, palette = palette)
                    assertEquals(JournalPaper.note(night), paperStrip.containerColor)
                    assertEquals(JournalPaper.margin(night), paperStrip.beaconColor)
                    assertEquals(Color.Transparent, paperStrip.beaconHaloColor)

                    // Pending-draft bead stays intact on bottom of handle
                    val glassDraft = resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = false)
                    val paperDraft = resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = true)
                    assertNotEquals(glassGoal.coreBarColor, glassDraft.beadColor)
                    assertEquals(JournalPaper.pine(night), paperDraft.beadColor)
                    assertEquals(4.5f, EDGE_HANDLE_DRAFT_BEAD_SIZE_DP, 0.01f)
                    assertEquals(7.0f, EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP, 0.01f)
                }
            }
            assertEquals("Paper Goal Mode resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun projectHubKeepAliveSessionStoreResetsOnFreshOpenAndRestoresUndoVisit() {
        val store = ProjectHubKeepAliveSessionStore()

        // 1. Fresh open on Overview tab
        val visitA = store.resolveOnOpen(hubKey = "visit-a", initialTab = HubPage.Overview.tabIndex)
        assertEquals(HubPage.Overview, visitA.navStack.current)
        assertEquals("active", visitA.issueFilter)

        // 2. User drills into Issues tab & switches filter, then hands off to chat
        val drilled = visitA.copy(
            navStack = visitA.navStack.push(HubPage.Issues),
            issueFilter = "all"
        )
        store.record("visit-a", drilled)

        // 3. Subsequent fresh open on Ideas tab with new hubKey starts cleanly on Ideas
        val visitB = store.resolveOnOpen(hubKey = "visit-b", initialTab = HubPage.Ideas.tabIndex)
        assertEquals(HubPage.Ideas, visitB.navStack.current)
        assertEquals("active", visitB.issueFilter)
        assertNotEquals(drilled.navStack, visitB.navStack)

        // 4. Undo Handoff re-opens visit-a -> restores exact drilled Issues stack & filter
        val restoredA = store.resolveOnOpen(hubKey = "visit-a", initialTab = HubPage.Overview.tabIndex)
        assertEquals(drilled, restoredA)
        assertTrue(restoredA.navStack.canPop)
        assertEquals(HubPage.Issues, restoredA.navStack.current)
        assertEquals("all", restoredA.issueFilter)

        // 5. Retention cleanup prunes closed visits while keeping retained handoff visits
        store.record("visit-b", visitB)
        store.retainOnly(setOf("visit-a"))
        assertEquals(drilled, store.snapshotFor("visit-a"))
        assertNull(store.snapshotFor("visit-b"))

        // 6. Static wiring invariants for P-1OE keep-alive overlay
        val mainActivity = stripComments(readMainSource("MainActivity.kt"))
        val hubSheet = stripComments(readMainSource("feature/workbench/ProjectHubSheet.kt"))
        assertTrue("MainActivity must pre-warm hub after idle delay", mainActivity.contains("delay(650L)"))
        assertTrue("MainActivity must mount ProjectHubKeepAliveOverlay in-window", mainActivity.contains("ProjectHubKeepAliveOverlay("))
        assertTrue("ProjectHubSheet must guard auto-refresh behind visible flag", hubSheet.contains("if (!visible) return@LaunchedEffect"))
        assertFalse("ProjectHubSheet must have 0 LocalPaperJournal.current", hubSheet.contains("LocalPaperJournal.current"))
        assertFalse("ProjectHubSheet must have 0 surfaceVariant", hubSheet.contains("surfaceVariant"))
        assertTrue("ProjectHubKeepAliveOverlay must isolate hidden focus", hubSheet.contains("canFocus = false"))
        assertTrue("ProjectHubKeepAliveOverlay must hide non-interactive subtree from a11y", hubSheet.contains("invisibleToUser()"))
        assertTrue("ProjectHubKeepAliveOverlay must use NestedScrollConnection", hubSheet.contains("NestedScrollConnection"))
        assertTrue("ProjectHubKeepAliveOverlay must clear focus on open", hubSheet.contains("focusManager.clearFocus(force = true)"))
        assertTrue("ProjectHubKeepAliveOverlay must hide keyboard on open", hubSheet.contains("keyboardController?.hide()"))
        assertTrue("Paper ProjectHubInWindowSheetContainer must use JournalPaper.page", hubSheet.contains("JournalPaper.page(night)"))
        assertTrue("Paper HubHeaderCtaPill must use JournalPaper.onSeal", hubSheet.contains("JournalPaper.onSeal(night)"))
        assertTrue("Paper HubHeaderCtaPill must use JournalPaper.warn", hubSheet.contains("JournalPaper.warn(night)"))
    }

    @Test
    fun paperCtaContrastAndZeroEmojiInRunProgressDetailAndGoalStripDecouplingHold() {
        for (night in listOf(false, true)) {
            val fg = JournalPaper.onSeal(night)
            val bg = JournalPaper.margin(night)
            val ratio = ContrastGuard.contrastRatio(fg.toArgb(), bg.toArgb())
            assertTrue("Paper CTA onSeal/margin contrast (night=$night) must be >= 4.5, was $ratio", ratio >= 4.5)
        }

        val emojiRegex = Regex("[\uD83C-\uDBFF][\uDC00-\uDFFF]")
        val detailSheet = stripComments(readMainSource("feature/workbench/progress/RunProgressDetailSheet.kt"))
        assertFalse("RunProgressDetailSheet must contain 0 emoji", emojiRegex.containsMatchIn(detailSheet))
        assertTrue("RunProgressDetailSheet must reuse vector RunProgressGoalIcon", detailSheet.contains("RunProgressGoalIcon("))
        assertTrue("RunProgressDetailSheet must render inside single LazyColumn", detailSheet.contains("LazyColumn("))
        assertTrue("RunProgressDetailSheet must use JournalPaper.card on Paper", detailSheet.contains("JournalPaper.card(night)"))
        assertTrue("RunProgressDetailSheet must use JournalPaper.note on Paper", detailSheet.contains("JournalPaper.note(night)"))
        assertTrue("RunProgressDetailSheet must use JournalPaper.pine on Paper", detailSheet.contains("JournalPaper.pine(night)"))

        val slashInput = stripComments(readMainSource("feature/workbench/slash/SlashComposerInput.kt"))
        assertTrue("SlashComposerInput must track local collapsedGoalIds", slashInput.contains("collapsedGoalIds"))
        assertTrue("SlashComposerInput must suppress duplicate GoalModeStatusStrip when progress bar shows goal", slashInput.contains("progressBarShowsGoal"))
    }
}
