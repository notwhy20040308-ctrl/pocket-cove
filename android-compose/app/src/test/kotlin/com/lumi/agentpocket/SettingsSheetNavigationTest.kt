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

        // Source-level contract checks: single Dialog + Crossfade preserved, X/Y wiring present, Paper stays 0 GlassProbe
        val base = File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }
        val settingsSheet = File(base, "feature/workbench/PocketSettingsSheet.kt").readText()
        val paperSettings = File(base, "core/theme/sheet/PaperSettingsPage.kt").readText()

        assertEquals("Must keep single persistent Dialog window for ISS-189", 1, Regex("\\bDialog\\(").findAll(settingsSheet).count())
        assertTrue("Must keep Crossfade for ISS-189 zero-flash theme switching", settingsSheet.contains("Crossfade("))
        assertTrue("Must use DialogBackPressInterceptor for Android 14/15 back handling", settingsSheet.contains("DialogBackPressInterceptor("))
        assertTrue("Must render compact `< 设置` back pill matching ProjectHubSheet", settingsSheet.contains("SettingsBackPill("))
        assertTrue("Must wire top exposed scrim tap to 1-step dismiss", settingsSheet.contains("SettingsSheetNavEvent.TopScrimTap"))
        assertTrue("Must wire persistent close button to 1-step dismiss", settingsSheet.contains("SettingsSheetNavEvent.CloseButtonTap"))
        assertTrue("Must wire drag handle release to 1-step dismiss", settingsSheet.contains("SettingsSheetNavEvent.DragReleased"))
        assertTrue("Must constrain sheet height via SettingsSheetSpec.SHEET_HEIGHT_FRACTION", settingsSheet.contains("SettingsSheetSpec.SHEET_HEIGHT_FRACTION"))
        assertTrue("Must preserve Paper Journal close button with zero GlassProbe", settingsSheet.contains("JournalCloseButton("))

        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse(
            "PaperSettingsPage must stay strictly 0 GlassProbe",
            glassCall.containsMatchIn(paperSettings.replace(comments, ""))
        )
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

    @Test
    fun settingsStateOwnershipDecoupledFromThemeCrossfadeInSource() {
        val base = File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }
        val mainActivity = File(base, "MainActivity.kt").readText()
        val settingsSheet = File(base, "feature/workbench/PocketSettingsSheet.kt").readText()
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val cleanMain = mainActivity.replace(comments, "")
        val cleanSheet = settingsSheet.replace(comments, "")

        // 1. MainActivity must NOT register an external SaveableStateProvider("overview") inside AdaptiveThemeBottomSheet
        assertFalse(
            "MainActivity must not wrap Overview in an outer SaveableStateProvider(\"overview\")",
            cleanMain.contains("""SaveableStateProvider("overview")""")
        )
        // 2. MainActivity hoists settingsDestination (rememberSaveable) and settingsScroll above AdaptiveThemeBottomSheet
        assertTrue(
            "settingsDestination should use rememberSaveable in MainActivity",
            cleanMain.contains("var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.Overview) }")
        )
        assertTrue(
            "settingsScroll must remain hoisted above AdaptiveThemeBottomSheet",
            cleanMain.contains("val settingsScroll = rememberScrollState()")
        )

        // 3. Brace-balanced audit: the Crossfade(...) { ... } block in PocketSettingsSheet.kt MUST NOT
        //    enclose AnimatedContent or SaveableStateProvider (ISS-207 root-cause invariant).
        val crossfadeStart = cleanSheet.indexOf("Crossfade(")
        assertTrue("Expected Crossfade( in PocketSettingsSheet.kt", crossfadeStart >= 0)
        val crossfadeBody = extractTrailingLambdaBlock(cleanSheet, crossfadeStart)
        assertFalse(
            "Theme Crossfade block must NEVER enclose AnimatedContent",
            crossfadeBody.contains("AnimatedContent(")
        )
        assertFalse(
            "Theme Crossfade block must NEVER enclose SaveableStateProvider",
            crossfadeBody.contains("SaveableStateProvider(")
        )
        assertTrue(
            "Theme Crossfade should render stateless SettingsSheetBackdropShell",
            crossfadeBody.contains("SettingsSheetBackdropShell(")
        )

        // 4. Single SaveableStateHolder + SaveableStateProvider lives outside Crossfade in AdaptiveThemeBottomSheet
        assertTrue(
            "AdaptiveThemeBottomSheet must own rememberSaveableStateHolder outside Crossfade",
            cleanSheet.contains("rememberSaveableStateHolder()")
        )
        assertTrue(
            "AdaptiveThemeBottomSheet must key pages via SettingsSheetStateOwnership.pageStateKey",
            cleanSheet.contains("SaveableStateProvider(SettingsSheetStateOwnership.pageStateKey(")
        )
    }

    private fun extractTrailingLambdaBlock(source: String, callStartIndex: Int): String {
        val openParen = source.indexOf('(', callStartIndex)
        require(openParen >= 0) { "Missing '(' after call at $callStartIndex" }
        var depth = 0
        var i = openParen
        while (i < source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            i++
        }
        val openBrace = source.indexOf('{', i + 1)
        require(openBrace >= 0) { "Missing trailing lambda '{' after call at $callStartIndex" }
        var braceDepth = 0
        var j = openBrace
        while (j < source.length) {
            when (source[j]) {
                '{' -> braceDepth++
                '}' -> {
                    braceDepth--
                    if (braceDepth == 0) return source.substring(openBrace, j + 1)
                }
            }
            j++
        }
        error("Unbalanced braces in trailing lambda at $callStartIndex")
    }
}
