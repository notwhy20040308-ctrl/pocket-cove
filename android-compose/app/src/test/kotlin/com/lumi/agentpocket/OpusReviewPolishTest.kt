package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Regression & static-audit suite for ISS-211 and ISS-212 (Opus art review polish):
 * - ISS-211: R14/P14 same-edge top clearance, pure-reading / 2D-map suppression of P14,
 *   R14 ear tab `systemGestureExclusion()`, and softened pearlescent rim on hovered Liquid Glass arc pills.
 * - ISS-212: Dual-skin attachment placeholders & file chips (zero Material `surfaceVariant` / emoji / heavy spinner,
 *   neutral `INLAY_CONTROL` for Liquid Glass, warm `JournalPaper.note` stationery with strictly 0 `GlassProbe` hits for Paper).
 */
class OpusReviewPolishTest {

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText()

    @Test
    fun iss211_topTuckedEarClearsSameSideHandleAndLeavesOppositeSideUnchanged() {
        val statusBar = 32.dp
        val tuckedBaseTop = statusBar + 8.dp // 40.dp when top bar is tucked
        val expandedBaseTop = statusBar + 102.dp // 134.dp when top bar is visible
        val expectedMinClearance = statusBar + EdgeHandleTopEarClearance // 32 + 76 = 108.dp (> 32 + 68dp R14 bottom)

        // Same side (LEFT ear + LEFT handle) pushes top bound strictly below R14 ear (14..68dp below status bar)
        val sameLeft = resolveEdgeHandleTopClearance(
            baseTop = tuckedBaseTop,
            statusBarTop = statusBar,
            handleLeft = true,
            topTuckedSide = ChromeTuckSide.LEFT,
        )
        assertEquals(expectedMinClearance, sameLeft)
        assertTrue(sameLeft > statusBar + 68.dp)

        // Same side (RIGHT ear + RIGHT handle) pushes top bound equally
        val sameRight = resolveEdgeHandleTopClearance(
            baseTop = tuckedBaseTop,
            statusBarTop = statusBar,
            handleLeft = false,
            topTuckedSide = ChromeTuckSide.RIGHT,
        )
        assertEquals(expectedMinClearance, sameRight)

        // Verify top-pinned P14 handle (fraction = 0f) starts strictly below R14 top ear
        val pinnedPlacement = placeEdgeHandle(
            viewport = 840.dp,
            topInset = sameRight,
            bottomInset = 140.dp,
            fraction = 0f,
        )
        assertEquals(expectedMinClearance, pinnedPlacement.handleTop)
        assertTrue("Pinned P14 hit top must clear R14 bottom (68dp)", pinnedPlacement.handleTop >= statusBar + 76.dp)

        // Opposite side does NOT add unnecessary downward shift
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.LEFT,
            ),
        )
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = true,
                topTuckedSide = ChromeTuckSide.RIGHT,
            ),
        )

        // Untucked top bar keeps baseTop as-is
        assertEquals(
            tuckedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = tuckedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.NONE,
            ),
        )

        // Already larger top inset (e.g. expanded top bar) is preserved without shrinking
        assertEquals(
            expandedBaseTop,
            resolveEdgeHandleTopClearance(
                baseTop = expandedBaseTop,
                statusBarTop = statusBar,
                handleLeft = false,
                topTuckedSide = ChromeTuckSide.RIGHT,
            ),
        )
    }

    @Test
    fun iss211_projectIdeasEdgeHidesInPureReadingModeAndMapMode() {
        // Normal chat session with project choices -> visible
        assertTrue(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = false,
                useMapMode = false,
            ),
        )

        // Pure reading mode suppresses P14 handle
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = true,
                useMapMode = false,
            ),
        )

        // 2D map mode suppresses P14 handle
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                pureReadingMode = false,
                useMapMode = true,
            ),
        )

        // Both active or explicit suppressedByReadingMode flag -> suppressed
        assertFalse(
            shouldShowProjectIdeasEdge(
                hasChoices = true,
                hasPendingApproval = false,
                hasOpenedAttachment = false,
                hasOpenedRichMedia = false,
                hasProcessTurn = false,
                suppressedByReadingMode = true,
            ),
        )

        // Static wiring check: both chat screens pass topTuckedSide and reading/map suppression to ProjectIdeasEdge
        val archipelagoSrc = readSource("feature/map/ArchipelagoChatScreen.kt")
        val journalSrc = readSource("feature/journal/JournalChatScreen.kt")
        assertTrue(archipelagoSrc.contains("topTuckedSide = chromeState.topSide"))
        assertTrue(archipelagoSrc.contains("suppressedByReadingMode = pureReadingMode || state.useMapMode"))
        assertTrue(journalSrc.contains("topTuckedSide = chromeState.topSide"))
        assertTrue(journalSrc.contains("suppressedByReadingMode = pureReadingMode || state.useMapMode"))
    }

    @Test
    fun iss211_chromeEarTabExcludesSystemGesturesAndArcPillUsesSoftPearlescentRim() {
        // R14 ear tab explicitly attaches .systemGestureExclusion() inside ImmersiveChromeEarTab
        val tuckSrc = readSource("feature/chat/ImmersiveChromeTuck.kt")
        val earTabBody = tuckSrc
            .substringAfter("internal fun BoxScope.ImmersiveChromeEarTab(")
            .substringBefore("internal fun resolveEarTabGlassMaterialTier()")
        assertTrue(
            "ImmersiveChromeEarTab must attach systemGestureExclusion() on its touch container",
            earTabBody.contains(".systemGestureExclusion()"),
        )

        // Hovered Liquid Glass arc pill rim stays delicate (<= 1.0dp, day alpha <= 0.65f, night alpha <= 0.50f)
        assertTrue(EDGE_ARC_ACTIVE_RIM_WIDTH_DP <= 1.0f)
        assertTrue(EDGE_ARC_ACTIVE_RIM_DAY_ALPHA <= 0.65f)
        assertTrue(EDGE_ARC_ACTIVE_RIM_NIGHT_ALPHA <= 0.50f)
        for (palette in listOf("cream", "sky", "mint")) {
            val daySpec = resolveEdgeArcGlassSpec(night = false, palette = palette)
            val nightSpec = resolveEdgeArcGlassSpec(night = true, palette = palette)
            assertTrue("Day rim width <= 1.0dp for $palette", daySpec.activeBorderWidthDp <= 1.0f)
            assertTrue("Day rim alpha <= 0.65f for $palette", daySpec.activeBorderColor.alpha <= 0.65f)
            assertTrue("Night rim width <= 1.0dp for $palette", nightSpec.activeBorderWidthDp <= 1.0f)
            assertTrue("Night rim alpha <= 0.50f for $palette", nightSpec.activeBorderColor.alpha <= 0.50f)
        }

        // Static check: LiquidGlassEdgeArcPill no longer hardcodes harsh 1.5.dp / 0.88f white frame
        val dockSrc = readSource("core/designsystem/sidebar/EdgeArcDock.kt")
        val glassPillBody = dockSrc
            .substringAfter("private fun LiquidGlassEdgeArcPill(")
            .substringBefore("private fun PaperEdgeArcPill(")
        assertFalse("LiquidGlassEdgeArcPill must not use harsh 1.5.dp white frame", glassPillBody.contains("1.5.dp"))
        assertFalse("LiquidGlassEdgeArcPill must not use harsh 0.88f alpha", glassPillBody.contains("0.88f"))
        assertTrue(glassPillBody.contains("spec.activeBorderWidthDp.dp"))
        assertTrue(glassPillBody.contains("spec.activeBorderColor"))
    }

    @Test
    fun iss212_attachmentBubbleUsesDualSkinMaterialAndVectorIconsWithZeroPaperGlassHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    // Paper skin: warm stationery stock + noteEdge + 8dp corners, strictly zero GlassMaterialTier & zero GlassProbe hits
                    val paperSpec = resolveAttachmentBubbleVisualSpec(
                        paper = true,
                        night = night,
                        palette = palette,
                        onAccentSurface = false,
                    )
                    assertTrue(paperSpec.paper)
                    assertNull("Paper attachment must not bind GlassMaterialTier", paperSpec.glassTier)
                    assertEquals(JournalPaper.note(night), paperSpec.containerFill)
                    assertEquals(JournalPaper.noteEdge(night), paperSpec.borderColor)
                    assertEquals(8f, paperSpec.imageCornerRadiusDp, 0.01f)
                    assertEquals(8f, paperSpec.fileCornerRadiusDp, 0.01f)
                    assertEquals(JournalPaper.stamp(palette, night), paperSpec.iconTint)
                    assertEquals(JournalPaper.ink(night), paperSpec.primaryInk)

                    // Liquid Glass skin (AI bubble / sheet): INLAY_CONTROL neutral translucent card
                    val glassSpec = resolveAttachmentBubbleVisualSpec(
                        paper = false,
                        night = night,
                        palette = palette,
                        onAccentSurface = false,
                    )
                    assertFalse(glassSpec.paper)
                    assertEquals(GlassMaterialTier.INLAY_CONTROL, glassSpec.glassTier)
                    assertTrue(glassSpec.borderWidthDp in 0.5f..0.85f)
                    assertTrue(glassSpec.containerFill.alpha in 0.05f..0.70f)

                    // Liquid Glass skin (user accent bubble): clean frosted white inlay with high-contrast white ink
                    val accentSpec = resolveAttachmentBubbleVisualSpec(
                        paper = false,
                        night = night,
                        palette = palette,
                        onAccentSurface = true,
                    )
                    assertEquals(GlassMaterialTier.INLAY_CONTROL, accentSpec.glassTier)
                    assertEquals(Color.White.red, accentSpec.primaryInk.red, 0.01f)
                    assertTrue(accentSpec.primaryInk.alpha >= 0.90f)
                }
            }
            assertTrue("Expected zero GlassProbe hits during spec resolution, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        // Static source audit on AttachmentBubbleItem & helpers
        val widgetsSrc = readSource("feature/map/chat/ArchipelagoStreamWidgets.kt")
        val attachmentSection = widgetsSrc
            .substringAfter("internal data class AttachmentBubbleVisualSpec(")
            .substringBefore("internal fun PacedStreamingMessageBody(")

        assertFalse("AttachmentBubbleItem must not use Material surfaceVariant", attachmentSection.contains("surfaceVariant"))
        assertFalse("AttachmentBubbleItem must not use Material onSurfaceVariant", attachmentSection.contains("onSurfaceVariant"))
        assertFalse("AttachmentBubbleItem must not use image emoji", attachmentSection.contains("🖼"))
        assertFalse("AttachmentBubbleItem must not use document emoji", attachmentSection.contains("📄"))
        assertFalse(
            "AttachmentBubbleItem must not use heavy Material CircularProgressIndicator",
            attachmentSection.contains("CircularProgressIndicator"),
        )
        assertTrue("AttachmentBubbleItem must render custom vector image frame icon", attachmentSection.contains("AttachmentImageFrameIcon("))
        assertTrue("AttachmentBubbleItem must render custom vector document fold icon", attachmentSection.contains("AttachmentDocumentFoldIcon("))
        assertTrue("AttachmentBubbleItem must render soft loading indicator", attachmentSection.contains("AttachmentSoftLoadingIndicator("))

        // Paper attachment container helper stays strictly free of any Liquid Glass / backdrop / GlassProbe calls
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val paperContainerBody = attachmentSection
            .substringAfter("private fun Modifier.paperAttachmentContainer(")
            .substringBefore("private fun Modifier.liquidGlassAttachmentContainer(")
        assertFalse("paperAttachmentContainer must stay strictly glass-free", glassCall.containsMatchIn(paperContainerBody))
        assertTrue("paperAttachmentContainer must use RoundedCornerShape", paperContainerBody.contains("RoundedCornerShape("))
    }
}
