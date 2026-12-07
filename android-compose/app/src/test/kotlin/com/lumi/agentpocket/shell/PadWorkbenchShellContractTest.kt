package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PadWorkbenchShellContractTest {

    @Test
    fun resolvePadShortcutActionCoversAllFifteenShortcuts() {
        assertEquals(
            PadShortcutAction.SEND_DRAFT,
            resolvePadShortcutAction(Key.Enter, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SEND_DRAFT,
            resolvePadShortcutAction(Key.NumPadEnter, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.FOCUS_SEARCH,
            resolvePadShortcutAction(Key.K, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.NEW_SESSION,
            resolvePadShortcutAction(Key.N, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.TOGGLE_LEFT_RAIL,
            resolvePadShortcutAction(Key.B, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.TOGGLE_RIGHT_DOCK,
            resolvePadShortcutAction(Key.Backslash, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_1,
            resolvePadShortcutAction(Key.One, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_2,
            resolvePadShortcutAction(Key.Two, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_3,
            resolvePadShortcutAction(Key.Three, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_4,
            resolvePadShortcutAction(Key.Four, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_5,
            resolvePadShortcutAction(Key.Five, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_6,
            resolvePadShortcutAction(Key.Six, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_1,
            resolvePadShortcutAction(Key.NumPad1, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.SELECT_DOCK_TAB_6,
            resolvePadShortcutAction(Key.NumPad6, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.OPEN_SETTINGS,
            resolvePadShortcutAction(Key.Comma, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.PREV_SESSION,
            resolvePadShortcutAction(Key.DirectionUp, isCtrlOrMeta = false, isAlt = true, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.NEXT_SESSION,
            resolvePadShortcutAction(Key.DirectionDown, isCtrlOrMeta = false, isAlt = true, isShift = false, slashMenuOpen = false)
        )
        assertEquals(
            PadShortcutAction.ESCAPE,
            resolvePadShortcutAction(Key.Escape, isCtrlOrMeta = false, isAlt = false, isShift = false, slashMenuOpen = false)
        )

        assertEquals(PadInspectorTab.GOAL, PadShortcutAction.SELECT_DOCK_TAB_1.toInspectorTab())
        assertEquals(PadInspectorTab.PROGRESS, PadShortcutAction.SELECT_DOCK_TAB_2.toInspectorTab())
        assertEquals(PadInspectorTab.SUBAGENTS, PadShortcutAction.SELECT_DOCK_TAB_3.toInspectorTab())
        assertEquals(PadInspectorTab.READER, PadShortcutAction.SELECT_DOCK_TAB_4.toInspectorTab())
        assertEquals(PadInspectorTab.TELEMETRY, PadShortcutAction.SELECT_DOCK_TAB_5.toInspectorTab())
        assertEquals(PadInspectorTab.OUTLINE, PadShortcutAction.SELECT_DOCK_TAB_6.toInspectorTab())
        assertNull(PadShortcutAction.ESCAPE.toInspectorTab())
    }

    @Test
    fun resolvePadShortcutActionYieldsCleanlyWhenSlashMenuOpenAndRejectsWrongModifiers() {
        assertNull(
            resolvePadShortcutAction(Key.DirectionUp, isCtrlOrMeta = false, isAlt = true, isShift = false, slashMenuOpen = true)
        )
        assertNull(
            resolvePadShortcutAction(Key.DirectionDown, isCtrlOrMeta = false, isAlt = true, isShift = false, slashMenuOpen = true)
        )
        assertNull(
            resolvePadShortcutAction(Key.Enter, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = true)
        )
        assertNull(
            resolvePadShortcutAction(Key.NumPadEnter, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = true)
        )
        assertNull(
            resolvePadShortcutAction(Key.Escape, isCtrlOrMeta = false, isAlt = false, isShift = false, slashMenuOpen = true)
        )

        // Wrong modifiers return null
        assertNull(
            resolvePadShortcutAction(Key.K, isCtrlOrMeta = false, isAlt = false, isShift = false, slashMenuOpen = false)
        )
        assertNull(
            resolvePadShortcutAction(Key.K, isCtrlOrMeta = true, isAlt = false, isShift = true, slashMenuOpen = false)
        )
        assertNull(
            resolvePadShortcutAction(Key.N, isCtrlOrMeta = true, isAlt = true, isShift = false, slashMenuOpen = false)
        )
        assertNull(
            resolvePadShortcutAction(Key.Escape, isCtrlOrMeta = true, isAlt = false, isShift = false, slashMenuOpen = false)
        )
    }

    @Test
    fun workbenchShellRegistryResolvesBuiltinsAndAllowsHigherPriorityCommunityOverride() {
        val preExisting = WorkbenchShellRegistry.registeredIds()
        ensureDefaultWorkbenchShellsRegistered()
        try {
            val phone = WorkbenchShellRegistry.resolve(classifyWindowWidth(390f), 390f, 844f)
            val mediumPad = WorkbenchShellRegistry.resolve(classifyWindowWidth(720f), 720f, 900f)
            val expandedPad = WorkbenchShellRegistry.resolve(classifyWindowWidth(1080f), 1080f, 720f)
            val widePad = WorkbenchShellRegistry.resolve(classifyWindowWidth(1280f), 1280f, 800f)

            assertEquals("phone_compact", phone?.id)
            assertEquals("phone_compact", mediumPad?.id)
            assertEquals("pad_workbench", expandedPad?.id)
            assertEquals("pad_workbench", widePad?.id)

            val communityPlugin = object : WorkbenchShellPlugin {
                override val id: String = "community_ultra_wide_shell"
                override val priority: Int = 500

                override fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean =
                    widthDp >= 1200f

                @Composable
                override fun Render(content: @Composable () -> Unit) {
                    content()
                }
            }

            WorkbenchShellRegistry.register(communityPlugin)
            try {
                assertEquals(
                    "community_ultra_wide_shell",
                    WorkbenchShellRegistry.resolve(classifyWindowWidth(1280f), 1280f, 800f)?.id
                )
                // Narrower Pad and Phone still resolve to built-in plugins
                assertEquals(
                    "pad_workbench",
                    WorkbenchShellRegistry.resolve(classifyWindowWidth(1080f), 1080f, 720f)?.id
                )
                assertEquals(
                    "phone_compact",
                    WorkbenchShellRegistry.resolve(classifyWindowWidth(390f), 390f, 844f)?.id
                )
            } finally {
                WorkbenchShellRegistry.unregister(communityPlugin.id)
            }

            assertEquals(
                "pad_workbench",
                WorkbenchShellRegistry.resolve(classifyWindowWidth(1280f), 1280f, 800f)?.id
            )
        } finally {
            if (PhoneWorkbenchShell.id !in preExisting) WorkbenchShellRegistry.unregister(PhoneWorkbenchShell.id)
            if (PadWorkbenchShell.id !in preExisting) WorkbenchShellRegistry.unregister(PadWorkbenchShell.id)
        }
    }

    @Test
    fun padPaneBudgetPreservesMinimumReadingWidthAcrossAllPadRegimes() {
        val padWidths = listOf(600f, 720f, 839f, 840f, 960f, 1079f, 1080f, 1280f)
        for (width in padWidths) {
            for (railMode in PadRailMode.entries) {
                for (rightOpen in listOf(false, true)) {
                    val budget = resolvePadPaneBudget(width, railMode, rightOpen)
                    assertTrue(
                        "Center width must stay >= $PAD_CENTER_MIN_WIDTH_DP at width=$width, rail=$railMode, right=$rightOpen (got ${budget.centerMinWidthDp})",
                        budget.centerMinWidthDp >= PAD_CENTER_MIN_WIDTH_DP
                    )
                    if (width < 840f) {
                        assertFalse("Medium must never allow side-by-side both panes", budget.allowSideBySideBoth)
                        if (railMode == PadRailMode.EXPANDED) {
                            assertTrue("Medium expanded rail must be overlay", budget.leftIsOverlay)
                        }
                        if (rightOpen) {
                            assertTrue("Medium right dock must be overlay", budget.rightIsOverlay)
                        }
                    } else if (width < 1080f) {
                        assertFalse("Expanded <1080dp must keep side panes mutually exclusive", budget.allowSideBySideBoth)
                        if (rightOpen && railMode == PadRailMode.EXPANDED) {
                            assertEquals(64, budget.leftRailWidthDp)
                        }
                    } else {
                        assertTrue("Wide expanded >=1080dp must allow side-by-side both panes", budget.allowSideBySideBoth)
                        if (railMode == PadRailMode.EXPANDED && rightOpen) {
                            assertEquals(268, budget.leftRailWidthDp)
                            assertEquals(380, budget.rightDockWidthDp)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun inspectorBadgesReflectRunProgressSliceAccurately() {
        val slice = RunProgressSlice(
            activeSessionId = "codex:pad-test",
            sessionGoal = RunProgressModels.RunGoal(title = "Ship Pad shell", status = "active"),
            liveTools = listOf(
                LiveToolActivity(id = "t1", name = "rg", state = "running"),
                LiveToolActivity(id = "t2", name = "git", state = "returned"),
            ),
            runProgress = RunProgressModels.RunProgressSnapshot(
                status = "running",
                subagents = listOf(
                    RunProgressModels.RunSubagentItem(id = "s1", label = "Worker 1", status = "running"),
                    RunProgressModels.RunSubagentItem(id = "s2", label = "Worker 2", status = "waiting"),
                    RunProgressModels.RunSubagentItem(id = "s3", label = "Worker 3", status = "completed"),
                ),
            ),
        )
        val badges = derivePadInspectorBadges(slice)
        assertTrue(badges.hasActiveGoal)
        assertTrue(badges.goalIsRunning)
        assertEquals(1, badges.runningToolCount)
        assertEquals(2, badges.activeSubagentCount)
    }

    @Test
    fun padRailSupportsFlipSideCollapseAndSingleLineProgressLabel() {
        val initial = PadRailDockState()
        assertFalse(initial.onRight)
        assertFalse(initial.collapsed)

        val flipped = initial.toggleSide()
        assertTrue(flipped.onRight)
        assertFalse(flipped.collapsed)

        val collapsedRight = flipped.toggleCollapsed()
        assertTrue(collapsedRight.onRight)
        assertTrue(collapsedRight.collapsed)

        val expandedRight = collapsedRight.toggleCollapsed()
        assertTrue(expandedRight.onRight)
        assertFalse(expandedRight.collapsed)

        assertEquals("进度", resolvePadRailProgressLabel(isRunning = false, elapsedCompact = "37s", defaultLabel = "进度"))
        assertEquals("37s", resolvePadRailProgressLabel(isRunning = true, elapsedCompact = "37s", defaultLabel = "进度"))
        assertEquals("进度", resolvePadRailProgressLabel(isRunning = true, elapsedCompact = "", defaultLabel = "进度"))
    }

    @Test
    fun padBottomDockWingsShowOnlyInLandscapeSinglePaneWithClosedImeAndSufficientWidth() {
        assertTrue(
            resolvePadBottomDockVisible(
                isLandscapePad = true,
                isSplitActive = false,
                imeVisible = false,
                availableWidthDp = 1024f,
            )
        )
        assertTrue(
            resolvePadBottomDockVisible(
                isLandscapePad = true,
                isSplitActive = false,
                imeVisible = false,
                availableWidthDp = PAD_BOTTOM_DOCK_MIN_WIDTH_DP,
            )
        )
        // Collapses automatically when IME soft keyboard opens so the composer stays spacious
        assertFalse(
            resolvePadBottomDockVisible(
                isLandscapePad = true,
                isSplitActive = false,
                imeVisible = true,
                availableWidthDp = 1024f,
            )
        )
        // Hidden in split view (top command bar handles split navigation)
        assertFalse(
            resolvePadBottomDockVisible(
                isLandscapePad = true,
                isSplitActive = true,
                imeVisible = false,
                availableWidthDp = 1280f,
            )
        )
        // Hidden on phone / portrait pad or narrow split windows
        assertFalse(
            resolvePadBottomDockVisible(
                isLandscapePad = false,
                isSplitActive = false,
                imeVisible = false,
                availableWidthDp = 1024f,
            )
        )
        assertFalse(
            resolvePadBottomDockVisible(
                isLandscapePad = true,
                isSplitActive = false,
                imeVisible = false,
                availableWidthDp = PAD_BOTTOM_DOCK_MIN_WIDTH_DP - 1f,
            )
        )
    }
}
