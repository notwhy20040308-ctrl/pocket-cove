package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for ISS-200 (P-1G3 / P-1G7 Option A):
 * Unified Settings Bottom Sheet with strict X/Y axis separation, exposed top home scrim,
 * drag-handle dismiss thresholds, and Glass/Paper dual-skin preservation.
 */
class SettingsSheetNavigationTest {

    private val subpages = listOf(
        SettingsDestination.Connection,
        SettingsDestination.Update,
        SettingsDestination.Telemetry,
        SettingsDestination.Diagnostics,
        SettingsDestination.About
    )

    @Test
    fun closeButtonTopScrimAndDragSwipeAlwaysDismissInOneStepFromOverviewAndEverySubpage() {
        val sheetHeight = 1000f
        for (destination in SettingsDestination.entries) {
            assertEquals(
                "Close button on $destination must 1-step dismiss entire settings sheet",
                SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.CloseButton),
                reduceSettingsSheetNavigation(destination, SettingsSheetNavEvent.CloseButtonTap)
            )
            assertEquals(
                "Top exposed scrim tap on $destination must 1-step dismiss entire settings sheet",
                SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.TopScrimTap),
                reduceSettingsSheetNavigation(destination, SettingsSheetNavEvent.TopScrimTap)
            )
            assertEquals(
                "Downward drag beyond distance threshold on $destination must 1-step dismiss entire sheet",
                SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.DragHandleSwipe, 0f),
                reduceSettingsSheetNavigation(
                    destination,
                    SettingsSheetNavEvent.DragReleased(
                        offsetPx = sheetHeight * 0.30f,
                        sheetHeightPx = sheetHeight,
                        velocityYPxPerSec = 0f
                    )
                )
            )
            assertEquals(
                "Fast downward flick on $destination must 1-step dismiss entire sheet",
                SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.DragHandleSwipe, 1600f),
                reduceSettingsSheetNavigation(
                    destination,
                    SettingsSheetNavEvent.DragReleased(
                        offsetPx = 40f,
                        sheetHeightPx = sheetHeight,
                        velocityYPxPerSec = 1600f
                    )
                )
            )
        }
    }

    @Test
    fun backPillAndSystemBackOnlyPopOneLevelOnSubpagesAndDismissAtOverview() {
        for (subpage in subpages) {
            assertEquals(
                "Navigating from Overview to $subpage should slide forward",
                SettingsSheetNavOutcome.Stay(subpage, SettingsSheetNavDirection.Forward),
                reduceSettingsSheetNavigation(
                    SettingsDestination.Overview,
                    SettingsSheetNavEvent.NavigateTo(subpage)
                )
            )
            assertEquals(
                "`< 设置` pill on $subpage must only return to Overview",
                SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Backward),
                reduceSettingsSheetNavigation(subpage, SettingsSheetNavEvent.BackPillTap)
            )
            assertEquals(
                "System Back on $subpage must only return to Overview (never dismiss sheet)",
                SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Backward),
                reduceSettingsSheetNavigation(subpage, SettingsSheetNavEvent.SystemBack)
            )
        }

        // System back on Overview dismisses the sheet cleanly back to Home
        assertEquals(
            SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.SystemBackAtOverview),
            reduceSettingsSheetNavigation(SettingsDestination.Overview, SettingsSheetNavEvent.SystemBack)
        )
        // Redundant NavigateTo same destination stays put with Reset direction
        assertEquals(
            SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Reset),
            reduceSettingsSheetNavigation(
                SettingsDestination.Overview,
                SettingsSheetNavEvent.NavigateTo(SettingsDestination.Overview)
            )
        )
    }

    @Test
    fun topExposedRatioAndDragHandleThresholdsMatchSpec() {
        // Sheet max height in 86%-88%, top exposed home area in 12%-14%
        assertTrue(
            "Sheet height fraction must be in 0.86..0.88, got ${SettingsSheetSpec.SHEET_HEIGHT_FRACTION}",
            SettingsSheetSpec.SHEET_HEIGHT_FRACTION in 0.86f..0.88f
        )
        assertTrue(
            "Top exposed fraction must be in 0.12..0.14, got ${SettingsSheetSpec.TOP_EXPOSED_FRACTION}",
            SettingsSheetSpec.TOP_EXPOSED_FRACTION in 0.12f..0.14f
        )
        assertEquals(
            1f,
            SettingsSheetSpec.SHEET_HEIGHT_FRACTION + SettingsSheetSpec.TOP_EXPOSED_FRACTION,
            0.0001f
        )

        val height = 1000f
        // Below distance & velocity thresholds -> snap back (do not dismiss)
        assertFalse(SettingsSheetSpec.shouldDismissOnDragRelease(120f, height, 200f))
        assertFalse(SettingsSheetSpec.shouldDismissOnDragRelease(240f, height, 0f))
        assertEquals(
            SettingsSheetNavOutcome.Stay(SettingsDestination.Connection, SettingsSheetNavDirection.Reset),
            reduceSettingsSheetNavigation(
                SettingsDestination.Connection,
                SettingsSheetNavEvent.DragReleased(offsetPx = 150f, sheetHeightPx = height, velocityYPxPerSec = 100f)
            )
        )

        // Just past distance threshold -> dismiss
        assertTrue(SettingsSheetSpec.shouldDismissOnDragRelease(241f, height, 0f))
        // Fast downward flick even with tiny offset -> dismiss
        assertTrue(SettingsSheetSpec.shouldDismissOnDragRelease(20f, height, 1201f))
        // Sharp upward flick cancels dismissal even past distance threshold
        assertFalse(SettingsSheetSpec.shouldDismissOnDragRelease(400f, height, -950f))
        // Invalid / unmeasured states never falsely dismiss
        assertFalse(SettingsSheetSpec.shouldDismissOnDragRelease(Float.NaN, height, 2000f))
        assertFalse(SettingsSheetSpec.shouldDismissOnDragRelease(300f, 0f, 2000f))
    }

    @Test
    fun dualSkinGeometryScrimAndSourceContractsArePreserved() {
        // Glass vs Paper corner grammar: 28.dp Glass, 14.dp Paper, 0.dp bottom flush to nav bar
        assertEquals(28f, SettingsSheetSpec.topCornerDp(paper = false), 0.001f)
        assertEquals(14f, SettingsSheetSpec.topCornerDp(paper = true), 0.001f)
        assertEquals(0f, SettingsSheetSpec.BOTTOM_CORNER_DP, 0.001f)

        // Scrim smoothly fades proportionally to drag offset for both skins & day/night
        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val atRest = SettingsSheetSpec.scrimAlpha(night, paper, offsetPx = 0f, sheetHeightPx = 1000f, entered = true)
                val halfway = SettingsSheetSpec.scrimAlpha(night, paper, offsetPx = 500f, sheetHeightPx = 1000f, entered = true)
                val dismissed = SettingsSheetSpec.scrimAlpha(night, paper, offsetPx = 1000f, sheetHeightPx = 1000f, entered = true)
                assertTrue("Resting scrim alpha must be positive", atRest > 0.20f)
                assertEquals(atRest * 0.5f, halfway, 0.001f)
                assertEquals(0f, dismissed, 0.001f)
            }
        }

    }

    @Test
    fun skinAndThemeCrossfadeNeverDuplicatesOverviewOrSubpageSaveableKeysAndPreservesDestination() {
        // Every destination maps to a unique, stable SaveableStateProvider key
        val keys = SettingsDestination.entries.map(SettingsSheetStateOwnership::pageStateKey)
        assertEquals("Every SettingsDestination must have a distinct state key", keys.size, keys.toSet().size)
        assertTrue(keys.all { it.isNotBlank() })

        // Rapid consecutive Glass <-> Paper / Day <-> Night / Palette switches may keep 2..4
        // SettingsChromeKey frames alive inside the backdrop Crossfade simultaneously.
        // Because page content is decoupled from the theme Crossfade, active SaveableStateProvider
        // keys stay strictly unique with zero duplicate "overview" registrations.
        val rapidChromeFrames = listOf(
            SettingsChromeKey(paper = false, night = false, palette = "mint"),
            SettingsChromeKey(paper = true, night = false, palette = "mint"),
            SettingsChromeKey(paper = true, night = true, palette = "mint"),
            SettingsChromeKey(paper = false, night = false, palette = "sky")
        )
        for (destination in SettingsDestination.entries) {
            val activeKeys = SettingsSheetStateOwnership.activePageStateKeys(
                visibleDestinations = listOf(destination),
                activeChromeFrames = rapidChromeFrames
            )
            assertEquals(
                "Single destination $destination during 4-frame rapid skin/theme crossfade must register exactly 1 key",
                listOf(SettingsSheetStateOwnership.pageStateKey(destination)),
                activeKeys
            )
            // Sheet stays open across skin/theme switches -> active destination is strictly preserved
            assertEquals(
                "Destination $destination must be preserved across skin/theme switches while sheet is open",
                destination,
                SettingsSheetStateOwnership.destinationAfterSkinOrThemeSwitch(sheetOpen = true, currentDestination = destination)
            )
            // Once sheet closes, next open cleanly resets to Overview
            assertEquals(
                SettingsDestination.Overview,
                SettingsSheetStateOwnership.destinationAfterSkinOrThemeSwitch(sheetOpen = false, currentDestination = destination)
            )
        }

        // Combined X-axis navigation (Overview <-> subpage) + simultaneous Glass <-> Paper crossfade
        // still keeps strictly disjoint keys (Overview + subpage, never duplicate Overview).
        for (subpage in subpages) {
            val combinedKeys = SettingsSheetStateOwnership.activePageStateKeys(
                visibleDestinations = listOf(SettingsDestination.Overview, subpage),
                activeChromeFrames = rapidChromeFrames
            )
            assertEquals(2, combinedKeys.size)
            assertEquals(2, combinedKeys.toSet().size)
            assertTrue(combinedKeys.contains(SettingsSheetStateOwnership.pageStateKey(SettingsDestination.Overview)))
            assertTrue(combinedKeys.contains(SettingsSheetStateOwnership.pageStateKey(subpage)))
        }
    }

}
