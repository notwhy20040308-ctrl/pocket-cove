package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Unit verification for Wave 26 / ISS-165:
 * elongated `[⏳ ━━━ ⚡]` send-mode runway + bidirectional physical morph trajectory engine,
 * mid-flight reversal continuity, strict rest-state zeroing, and Paper Journal zero GlassProbe isolation.
 */
class SendModeLiquidPhysicsTest {

    private val slotFraction = ComposerToolbarMetrics.MODE_TOGGLE_SLOT_FRACTION

    @Test
    fun elongatedRunwayMetricsStayInTargetRangeAndFitNarrowPhoneToolbarWithoutOverflow() {
        assertEquals(38, ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP)
        assertTrue(
            "Slot width (${ComposerToolbarMetrics.MODE_TOGGLE_ITEM_WIDTH_DP}dp) should be ~40dp",
            ComposerToolbarMetrics.MODE_TOGGLE_ITEM_WIDTH_DP in 38..42,
        )
        assertTrue(
            "Middle runway gap (${ComposerToolbarMetrics.MODE_TOGGLE_RUNWAY_GAP_DP}dp) must be 16..20dp",
            ComposerToolbarMetrics.MODE_TOGGLE_RUNWAY_GAP_DP in 16..20,
        )
        assertTrue(
            "Total capsule width (${ComposerToolbarMetrics.MODE_TOGGLE_TOTAL_WIDTH_DP}dp) must sit in 96..104dp",
            ComposerToolbarMetrics.MODE_TOGGLE_TOTAL_WIDTH_DP in 96..104,
        )

        // Narrow 360dp phone budget: outer 24dp + toolbar inner 24dp => 312dp available
        val availableInnerDp = 360 - 24 - ComposerToolbarMetrics.TOOLBAR_HORIZONTAL_PADDING_DP * 2
        val leftGroupDp = ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP * 3 + ComposerToolbarMetrics.LEFT_GROUP_SPACING_DP * 2
        val rightGroupDp = ComposerToolbarMetrics.MODE_TOGGLE_TOTAL_WIDTH_DP +
            ComposerToolbarMetrics.RIGHT_GROUP_SPACING_DP +
            ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP
        val breathingSpaceDp = availableInnerDp - leftGroupDp - rightGroupDp
        assertTrue(
            "Narrow 360dp phone toolbar must retain >= 24dp breathing space (got ${breathingSpaceDp}dp)",
            breathingSpaceDp >= 24,
        )
    }

    @Test
    fun queueToSteerMorphCompressesInBeat1StreaksInBeat2AndBurstsIntoRightSlotInBeat3() {
        val start = resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, 0f, slotFraction)
        assertEquals(0f, start.leftFraction, 0.0001f)
        assertEquals(slotFraction, start.rightFraction, 0.0001f)
        assertEquals(1f, start.widthRatio(slotFraction), 0.0001f)
        assertEquals(1f, start.heightScale, 0.0001f)
        assertEquals(0f, start.glowBoost, 0.0001f)
        assertEquals(1f, start.lightningScale, 0.0001f)
        assertEquals(0f, start.hourglassRotationDeg, 0.0001f)
        assertEquals(0f, start.hourglassSinkDp, 0.0001f)

        // Beat 1 (0.00..0.26): tightens into a high-energy bead (widthRatio < 0.65, slight height swell, glow ramps up)
        val beat1Samples = (1..26).map { i ->
            resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, i / 100f, slotFraction)
        }
        val minBeat1Width = beat1Samples.minOf { it.widthRatio(slotFraction) }
        val maxBeat1Height = beat1Samples.maxOf { it.heightScale }
        val maxBeat1Glow = beat1Samples.maxOf { it.glowBoost }
        assertTrue("Beat 1 must compress into a tight bead (widthRatio < 0.65, got $minBeat1Width)", minBeat1Width < 0.65f)
        assertTrue("Beat 1 must swell slightly in height (> 1.02, got $maxBeat1Height)", maxBeat1Height > 1.02f)
        assertTrue("Beat 1 must build glow charge (> 0.60, got $maxBeat1Glow)", maxBeat1Glow > 0.60f)

        // Beat 2 (0.26..0.58): high-velocity aerodynamic streak (widthRatio > 1.20 && heightScale < 0.85)
        val beat2Samples = (27..58).map { i ->
            resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, i / 100f, slotFraction)
        }
        val hasStreakPeak = beat2Samples.any { it.widthRatio(slotFraction) > 1.20f && it.heightScale < 0.85f }
        val maxBeat2Width = beat2Samples.maxOf { it.widthRatio(slotFraction) }
        val minBeat2Height = beat2Samples.minOf { it.heightScale }
        assertTrue(
            "Beat 2 must simultaneously stretch (>1.20) & flatten (<0.85) (maxW=$maxBeat2Width, minH=$minBeat2Height)",
            hasStreakPeak,
        )

        // Beat 3 (0.58..1.00): impact overshoot (> 1.02) + electric lightning bolt pulse (1.0 -> 1.22 -> 1.0)
        val beat3Samples = (59..99).map { i ->
            resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, i / 100f, slotFraction)
        }
        val maxBeat3Width = beat3Samples.maxOf { it.widthRatio(slotFraction) }
        val maxBeat3Height = beat3Samples.maxOf { it.heightScale }
        val maxLightningScale = beat3Samples.maxOf { it.lightningScale }
        assertTrue("Beat 3 must overshoot width (> 1.02, got $maxBeat3Width)", maxBeat3Width > 1.02f)
        assertTrue("Beat 3 must overshoot height (> 1.03, got $maxBeat3Height)", maxBeat3Height > 1.03f)
        assertTrue("Beat 3 must trigger ~1.22x lightning bolt pulse (got $maxLightningScale)", maxLightningScale >= 1.20f)

        // Terminal rest state strictly zeroed & seated in right slot
        val end = resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, 1f, slotFraction)
        assertEquals(1f - slotFraction, end.leftFraction, 0.0001f)
        assertEquals(1f, end.rightFraction, 0.0001f)
        assertEquals(1f, end.widthRatio(slotFraction), 0.0001f)
        assertEquals(1f, end.heightScale, 0.0001f)
        assertEquals(0f, end.glowBoost, 0.0001f)
        assertEquals(1f, end.lightningScale, 0.0001f)
        assertEquals(0f, end.hourglassRotationDeg, 0.0001f)
        assertEquals(0f, end.hourglassSinkDp, 0.0001f)
    }

    @Test
    fun steerToQueueMorphFormsWideViscousBridgeTrailsSlowlyFlipsHourglass180AndRunsSignificantlySlower() {
        val steerMs = SendModeMotionSpec.morphDurationMs(SendModeMorphDirection.QUEUE_TO_STEER)
        val queueMs = SendModeMotionSpec.morphDurationMs(SendModeMorphDirection.STEER_TO_QUEUE)
        assertTrue(
            "Steer -> Queue duration ($queueMs ms) must be >= 1.8x Queue -> Steer ($steerMs ms)",
            queueMs.toFloat() / steerMs.toFloat() >= 1.8f,
        )

        val start = resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, 0f, slotFraction)
        assertEquals(1f - slotFraction, start.leftFraction, 0.0001f)
        assertEquals(1f, start.rightFraction, 0.0001f)
        assertEquals(0f, start.glowBoost, 0.0001f)
        assertEquals(0f, start.hourglassRotationDeg, 0.0001f)
        assertEquals(0f, start.hourglassSinkDp, 0.0001f)

        // Beat 1 (0.00..0.32): never compresses into a bead; right tail stays anchored while left extends wide liquid bridge
        val beat1Samples = (1..32).map { i ->
            resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, i / 100f, slotFraction)
        }
        val minBeat1Width = beat1Samples.minOf { it.widthRatio(slotFraction) }
        val maxBeat1Width = beat1Samples.maxOf { it.widthRatio(slotFraction) }
        val beat1End = beat1Samples.last()
        assertTrue("Steer -> Queue must never shrink into a tight bead in Beat 1 (minW=$minBeat1Width)", minBeat1Width >= 0.99f)
        assertTrue("Steer -> Queue must stretch a wide liquid bridge (> 1.25, got $maxBeat1Width)", maxBeat1Width > 1.25f)
        assertTrue("Right tail must remain anchored near right edge at end of Beat 1 (got ${beat1End.rightFraction})", beat1End.rightFraction >= 0.96f)
        assertTrue("Bridge height must soften to ~0.90 (got ${beat1End.heightScale})", beat1End.heightScale in 0.87f..0.93f)

        // Beat 2 (0.32..0.84): leading edge settles into left slot significantly ahead of trailing right tail
        val midReflow = resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, 0.58f, slotFraction)
        val leftProgress = 1f - (midReflow.leftFraction / (1f - slotFraction))
        val rightProgress = (1f - midReflow.rightFraction) / (1f - slotFraction)
        assertTrue(
            "Leading left edge ($leftProgress) must flow into left slot faster than reluctant trailing tail ($rightProgress)",
            leftProgress > rightProgress + 0.18f,
        )
        assertTrue("Mid-reflow must retain wide viscous bridge (> 1.25, got ${midReflow.widthRatio(slotFraction)})", midReflow.widthRatio(slotFraction) > 1.25f)

        // Beat 3 (0.84..1.00): hourglass dips ~1.2dp gently on settle and returns cleanly to 0dp
        val settleDipSamples = (80..99).map { i ->
            resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, i / 100f, slotFraction)
        }
        val maxSinkDp = settleDipSamples.maxOf { it.hourglassSinkDp }
        assertTrue("Hourglass must gently dip ~1.2dp on settle (got $maxSinkDp)", maxSinkDp in 1.05f..1.30f)

        // Terminal rest state: strictly seated in left slot, zero residual glow/sink/deformation, full 180° flip completed
        val end = resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, 1f, slotFraction)
        assertEquals(0f, end.leftFraction, 0.0001f)
        assertEquals(slotFraction, end.rightFraction, 0.0001f)
        assertEquals(1f, end.widthRatio(slotFraction), 0.0001f)
        assertEquals(1f, end.heightScale, 0.0001f)
        assertEquals(0f, end.glowBoost, 0.0001f)
        assertEquals(1f, end.lightningScale, 0.0001f)
        assertEquals(180f, end.hourglassRotationDeg, 0.0001f)
        assertEquals(0f, end.hourglassSinkDp, 0.0001f)
    }

    @Test
    fun midFlightReversalBlendsContinuouslyWithoutSnapJumpAndPreservesPaperZeroGlassProbe() {
        val midFlight = resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, 0.42f, slotFraction)
        val reversalStart = resolveSendModeThumbMorph(
            direction = SendModeMorphDirection.STEER_TO_QUEUE,
            progress = 0f,
            slotWidthFraction = slotFraction,
            interruptStart = midFlight,
        )
        assertEquals("Reversal at p=0 must match interrupted leftFraction exactly", midFlight.leftFraction, reversalStart.leftFraction, 0.0001f)
        assertEquals("Reversal at p=0 must match interrupted rightFraction exactly", midFlight.rightFraction, reversalStart.rightFraction, 0.0001f)
        assertEquals("Reversal at p=0 must match interrupted heightScale exactly", midFlight.heightScale, reversalStart.heightScale, 0.0001f)
        assertEquals("Reversal at p=0 must match interrupted colorMix exactly", midFlight.colorMix, reversalStart.colorMix, 0.0001f)

        val reversalStep1 = resolveSendModeThumbMorph(
            direction = SendModeMorphDirection.STEER_TO_QUEUE,
            progress = 0.02f,
            slotWidthFraction = slotFraction,
            interruptStart = midFlight,
        )
        assertTrue(
            "Early reversal frame must remain smooth without jumping",
            abs(reversalStep1.leftFraction - midFlight.leftFraction) < 0.04f &&
                abs(reversalStep1.rightFraction - midFlight.rightFraction) < 0.04f,
        )
        val reversalEnd = resolveSendModeThumbMorph(
            direction = SendModeMorphDirection.STEER_TO_QUEUE,
            progress = 1f,
            slotWidthFraction = slotFraction,
            interruptStart = midFlight,
        )
        assertEquals(0f, reversalEnd.leftFraction, 0.0001f)
        assertEquals(slotFraction, reversalEnd.rightFraction, 0.0001f)
        assertEquals(0f, reversalEnd.glowBoost, 0.0001f)
        assertEquals(0f, reversalEnd.hourglassSinkDp, 0.0001f)

        // Pure physics engine + Paper Journal strip tokens must trigger strictly 0 GlassProbe hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (p in listOf(0f, 0.15f, 0.26f, 0.42f, 0.70f, 0.90f, 1f)) {
                resolveSendModeThumbMorph(SendModeMorphDirection.QUEUE_TO_STEER, p, slotFraction)
                resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, p, slotFraction)
            }
            JournalPaper.card(false)
            JournalPaper.inset(false)
            JournalPaper.stamp("mint", false)
            JournalPaper.ruleStrong(false)
            assertEquals("Pure send-mode physics & Paper strip tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Source checks: both Liquid Glass and Paper Journal share pure resolveSendModeThumbMorph via single Animatable(0f) + drawBehind, zero GlassProbe in Paper
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val physicsSrc = readCode("feature/workbench/SendModeLiquidPhysics.kt")
        assertTrue("Physics driver must use single Animatable(0f)", physicsSrc.contains("Animatable(0f)"))
        assertFalse("Physics driver must never call GlassProbe or liquidGlass", physicsSrc.contains("liquidGlass") || physicsSrc.contains("GlassProbe"))

        val chromeSrc = readCode("feature/workbench/chrome/SendModeChrome.kt")
        val sendModeBlock = chromeSrc.substringAfter("internal fun SendModeChoices(")
        assertTrue("SendModeChoices must use rememberSendModeThumbMorphState", sendModeBlock.contains("rememberSendModeThumbMorphState("))
        assertTrue("SendModeChoices must draw thumb in drawBehind", sendModeBlock.contains(".drawBehind"))
        assertTrue("SendModeChoices must preserve ComposerMicroTooltipAnchor", sendModeBlock.contains("ComposerMicroTooltipAnchor("))

        val paperSrc = readCode("core/theme/sheet/PaperSendModeStrip.kt")
        assertTrue("PaperSendModeStrip must reuse rememberSendModeThumbMorphState", paperSrc.contains("rememberSendModeThumbMorphState("))
        assertTrue("PaperSendModeStrip must draw thumb in drawBehind", paperSrc.contains(".drawBehind"))
        assertTrue("PaperSendModeStrip must preserve ComposerMicroTooltipAnchor", paperSrc.contains("ComposerMicroTooltipAnchor("))
        assertTrue("PaperSendModeStrip must consume SendModeMotionSpec.resolvePaperColors", paperSrc.contains("SendModeMotionSpec.resolvePaperColors("))
        assertFalse("PaperSendModeStrip must remain strictly free of liquidGlass", paperSrc.contains("liquidGlass"))
        assertFalse("PaperSendModeStrip must remain strictly free of GlassProbe", paperSrc.contains("GlassProbe"))
    }

    @Test
    fun queueActiveIndicatorUsesWarmSandGoldAcrossBothSkinsAndSmoothlyTransitionsDuringReflow() {
        fun sat(c: Color): Float {
            val hi = max(c.red, max(c.green, c.blue))
            val lo = min(c.red, min(c.green, c.blue))
            return if (hi <= 0.0001f) 0f else (hi - lo) / hi
        }
        fun hue(c: Color): Float {
            val hi = max(c.red, max(c.green, c.blue))
            val lo = min(c.red, min(c.green, c.blue))
            val d = hi - lo
            if (d <= 0.0001f) return 0f
            val h = when (hi) {
                c.red -> 60f * (((c.green - c.blue) / d) % 6f)
                c.green -> 60f * (((c.blue - c.red) / d) + 2f)
                else -> 60f * (((c.red - c.green) / d) + 4f)
            }
            return if (h < 0f) h + 360f else h
        }

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val glass = SendModeMotionSpec.resolveGlassColors(night, palette)
                    val paper = SendModeMotionSpec.resolvePaperColors(night, palette)

                    // Strictly warm sand-gold / amber (never neutral grey: R > G > B and rich saturation)
                    assertTrue("Glass queue icon must be warm amber (night=$night, $palette)", glass.queueActiveIcon.red > glass.queueActiveIcon.green && glass.queueActiveIcon.green > glass.queueActiveIcon.blue)
                    assertTrue("Glass queue icon saturation >= 0.40", sat(glass.queueActiveIcon) >= 0.40f)
                    assertTrue("Glass queue icon hue in warm gold 26..48 deg", hue(glass.queueActiveIcon) in 26f..48f)
                    assertTrue("Glass queue fill carries warm amber tint (sat >= 0.18)", sat(glass.queueActiveFill) >= 0.18f)
                    assertTrue("Glass queue rim carries warm gold glow (sat >= 0.40)", sat(glass.queueActiveRim) >= 0.40f)

                    assertTrue("Paper queue icon must be warm ochre-gold (night=$night, $palette)", paper.queueActiveIcon.red > paper.queueActiveIcon.green && paper.queueActiveIcon.green > paper.queueActiveIcon.blue)
                    assertTrue("Paper queue icon saturation >= 0.40", sat(paper.queueActiveIcon) >= 0.40f)
                    assertTrue("Paper queue icon hue in warm gold 26..48 deg", hue(paper.queueActiveIcon) in 26f..48f)
                    assertTrue("Paper queue fill carries warm sand tint (sat >= 0.18)", sat(paper.queueActiveFill) >= 0.18f)
                }
            }
            assertEquals("Warm sand-gold send-mode resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // During Steer -> Queue viscous reflow, colorMix smoothly transitions from 1.0 (Steer) -> 0.0 (warm sand-gold Queue)
        val reflowMixes = listOf(0f, 0.25f, 0.45f, 0.65f, 0.85f, 1f).map { p ->
            resolveSendModeThumbMorph(SendModeMorphDirection.STEER_TO_QUEUE, p, slotFraction).colorMix
        }
        assertEquals(1f, reflowMixes.first(), 0.001f)
        assertEquals(0f, reflowMixes.last(), 0.001f)
        for (i in 1 until reflowMixes.size) {
            assertTrue("Steer -> Queue colorMix must decrease monotonically toward warm sand-gold", reflowMixes[i] <= reflowMixes[i - 1] + 0.0001f)
        }
        assertTrue("Mid-bridge colorMix should be genuinely blended between Steer and warm sand-gold", reflowMixes[2] in 0.15f..0.85f)
    }
}
