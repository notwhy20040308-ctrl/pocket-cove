package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-225: Brand golden 42% starburst motion, home loading/empty states, dual-skin Paper isolation,
 * and reduceMotion contract tests.
 */
class BrandStarburstMotionTest {

    private val commentsRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    private val glassCallRegex = Regex("""\b(liquidGlass\w*|glassInlay|drawBackdrop|GlassProbe\.hit)\s*\(""")
    private val emojiRegex = Regex("""[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF]""")

    private fun readMainSource(relativePath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relativePath")
        assertTrue("Expected source file at ${file.path}", file.exists())
        return file.readText()
    }

    private fun stripComments(src: String): String = src.replace(commentsRegex, "")

    @Test
    fun phaseResolverEnforcesZeroScaleJitterAcrossAllAnglesAndModes() {
        val angles = (-12..72).map { i -> (i * (2.0 * PI / 72.0)).toFloat() }
        for (reduceMotion in listOf(false, true)) {
            for (theta in angles) {
                val state = resolveBrandStarburstPhase(phaseRadians = theta, reduceMotion = reduceMotion)
                assertEquals("left scale must stay strictly 1f at theta=$theta", 1f, state.left.scale, 0.00001f)
                assertEquals("center scale must stay strictly 1f at theta=$theta", 1f, state.center.scale, 0.00001f)
                assertEquals("right scale must stay strictly 1f at theta=$theta", 1f, state.right.scale, 0.00001f)
                assertTrue("left alpha in bounds: ${state.left.alpha}", state.left.alpha in 0.30f..1.0f)
                assertTrue("center alpha in bounds: ${state.center.alpha}", state.center.alpha in 0.45f..1.0f)
                assertTrue("right alpha in bounds: ${state.right.alpha}", state.right.alpha in 0.30f..1.0f)
                assertTrue("haloAlpha in bounds: ${state.haloAlpha}", state.haloAlpha in 0.10f..0.40f)
            }
        }
    }

    @Test
    fun activePhaseProduces120DegreeLightFlowRippleAcrossThreeStars() {
        val step = (2.0 * PI / 3.0).toFloat()
        val atLeftPeak = resolveBrandStarburstPhase((PI / 2.0).toFloat(), reduceMotion = false)
        val atCenterPeak = resolveBrandStarburstPhase((PI / 2.0).toFloat() + step, reduceMotion = false)
        val atRightPeak = resolveBrandStarburstPhase((PI / 2.0).toFloat() + 2f * step, reduceMotion = false)

        assertTrue(atLeftPeak.animated)
        assertTrue(atCenterPeak.animated)
        assertTrue(atRightPeak.animated)

        // Left peaks first
        assertEquals(0.90f, atLeftPeak.left.alpha, 0.001f)
        assertTrue("left peak must exceed right at theta=pi/2", atLeftPeak.left.alpha > atLeftPeak.right.alpha + 0.30f)

        // Center peaks 120 degrees later
        assertEquals(1.00f, atCenterPeak.center.alpha, 0.001f)
        assertTrue("center peak must exceed left at theta=pi/2+120deg", atCenterPeak.center.alpha > atCenterPeak.left.alpha + 0.35f)
        assertTrue("center peak must exceed right at theta=pi/2+120deg", atCenterPeak.center.alpha > atCenterPeak.right.alpha + 0.35f)

        // Right peaks 240 degrees later
        assertEquals(0.90f, atRightPeak.right.alpha, 0.001f)
        assertTrue("right peak must exceed left at theta=pi/2+240deg", atRightPeak.right.alpha > atRightPeak.left.alpha + 0.30f)
    }

    @Test
    fun reduceMotionDisablesLoopAndReturnsFixedStaticLuminance() {
        val sampleAngles = listOf(0f, 0.7f, (PI / 2.0).toFloat(), PI.toFloat(), 4.9f, (2.0 * PI).toFloat())
        val expected = resolveBrandStarburstPhase(0f, reduceMotion = true)

        assertFalse("reduceMotion must mark phase as non-animated", expected.animated)
        assertEquals(1f, expected.left.scale, 0.00001f)
        assertEquals(1f, expected.center.scale, 0.00001f)
        assertEquals(1f, expected.right.scale, 0.00001f)
        assertTrue("center star must stay visually primary in static reduceMotion state", expected.center.alpha > expected.left.alpha)
        assertEquals("satellites must be symmetric in static reduceMotion state", expected.left.alpha, expected.right.alpha, 0.0001f)

        for (theta in sampleAngles) {
            assertEquals("reduceMotion must ignore phaseRadians=$theta", expected, resolveBrandStarburstPhase(theta, reduceMotion = true))
        }

        assertEquals(0 to 0, resolveBrandStarburstTransitionMillis(paper = false, reduceMotion = true))
        assertEquals(0 to 0, resolveBrandStarburstTransitionMillis(paper = true, reduceMotion = true))
    }

    @Test
    fun homeSessionsSurfacePhaseDistinguishesLoadingEmptyAndContent() {
        assertEquals(HomeSessionsSurfacePhase.LOADING, resolveHomeSessionsSurfacePhase(sessionCount = 0, loading = true))
        assertEquals(HomeSessionsSurfacePhase.EMPTY, resolveHomeSessionsSurfacePhase(sessionCount = 0, loading = false))
        assertEquals(HomeSessionsSurfacePhase.CONTENT, resolveHomeSessionsSurfacePhase(sessionCount = 1, loading = true))
        assertEquals(HomeSessionsSurfacePhase.CONTENT, resolveHomeSessionsSurfacePhase(sessionCount = 5, loading = false))

        val (paperEnter, paperExit) = resolveBrandStarburstTransitionMillis(paper = true, reduceMotion = false)
        val (glassEnter, glassExit) = resolveBrandStarburstTransitionMillis(paper = false, reduceMotion = false)
        assertTrue("Paper enter cadence ($paperEnter) should be crisp and faster than Glass ($glassEnter)", paperEnter in 120..200 && paperEnter < glassEnter)
        assertTrue("Exit cadence should be shorter than enter cadence", paperExit < paperEnter && glassExit < glassEnter)
    }

    @Test
    fun paperPathTriggersStrictlyZeroGlassProbeHitsAndSourceContractsHold() {
        // 1. Runtime GlassProbe trace verification across all Paper (night, palette) combinations
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val geo = resolveBrandStarburstClusterGeometry()
            assertTrue(geo.centerPrimary.rx > geo.leftSatellite.rx)
            assertTrue(geo.centerPrimary.rx > geo.rightSatellite.rx)
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val spec = resolveBrandStarburstSurfaceSpec(night = night, palette = palette, paper = true)
                    assertTrue(spec.paper)
                    assertEquals(JournalPaper.ink(night), spec.titleInk)
                    assertEquals(JournalPaper.inkMuted(night), spec.subtitleInk)
                    Modifier.journalCard(night = night, cornerRadius = 5.dp)
                }
            }
            resolveBrandStarburstPhase(1.25f, reduceMotion = false)
            resolveBrandStarburstPhase(1.25f, reduceMotion = true)
            assertEquals("Paper BrandStarburstMotion path must incur 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 2. Static audit on BrandStarburstMotion.kt
        val motionCode = stripComments(readMainSource("core/designsystem/BrandStarburstMotion.kt"))
        assertTrue("BrandStarburstMotion.kt must reuse unified addSculptedStarburst geometry", motionCode.contains("addSculptedStarburst("))
        assertFalse("BrandStarburstMotion.kt must not use legacy quadraticTo star paths", motionCode.contains("quadraticTo("))
        assertFalse("BrandStarburstMotion.kt must never use MaterialTheme surfaceVariant gray cards", motionCode.contains("surfaceVariant"))
        assertFalse("BrandStarburstMotion.kt must never contain emoji icons", emojiRegex.containsMatchIn(motionCode))
        assertFalse("BrandStarburstMotion.kt must add 0 LocalPaperJournal.current forks", motionCode.contains("LocalPaperJournal.current"))

        // 3. Extract Paper-specific composable bodies and assert strictly 0 glass calls in Paper paths
        fun extractFunction(source: String, signature: String): String {
            val start = source.indexOf(signature)
            assertTrue("Expected function $signature in BrandStarburstMotion.kt", start >= 0)
            val tail = source.substring(start + signature.length)
            val nextFn = tail.indexOf("\n@Composable").let { idx ->
                val nextPrivate = tail.indexOf("\nprivate fun ")
                listOf(idx, nextPrivate).filter { it >= 0 }.minOrNull() ?: tail.length
            }
            return signature + tail.substring(0, nextFn)
        }
        val paperSections = listOf(
            "BrandStarburstClusterCanvas" to extractFunction(motionCode, "private fun BrandStarburstClusterCanvas("),
            "PaperBrandStarburstLoader" to extractFunction(motionCode, "private fun PaperBrandStarburstLoader("),
            "PaperBrandStarburstEmptyState" to extractFunction(motionCode, "private fun PaperBrandStarburstEmptyState("),
            "PaperSealMedallionBackdrop" to extractFunction(motionCode, "private fun PaperSealMedallionBackdrop(")
        )
        for ((name, body) in paperSections) {
            assertFalse("$name must have strictly 0 LiquidGlass / GlassProbe calls", glassCallRegex.containsMatchIn(body))
        }

        // 4. Dual-skin Home screen wiring & contract preservation audit
        val glassHome = stripComments(readMainSource("feature/workbench/PlatformWorkbenchScreen.kt"))
        assertTrue("Glass Home must mount BrandStarburstLoader", glassHome.contains("BrandStarburstLoader("))
        assertTrue("Glass Home must mount BrandStarburstEmptyState", glassHome.contains("BrandStarburstEmptyState("))
        assertTrue("Glass Home must preserve HomeUiLayoutMountProof", glassHome.contains("HomeUiLayoutMountProof("))
        assertTrue("Glass Home must preserve PendingInteractionHomeBanner", glassHome.contains("PendingInteractionHomeBanner("))
        assertTrue("Glass Home must preserve HomeRecentSessionsCard", glassHome.contains("HomeRecentSessionsCard("))

        val paperHome = stripComments(readMainSource("feature/journal/JournalDirectoryScreen.kt"))
        assertTrue("Paper Home must mount BrandStarburstLoader", paperHome.contains("BrandStarburstLoader("))
        assertTrue("Paper Home must mount BrandStarburstEmptyState", paperHome.contains("BrandStarburstEmptyState("))
        assertTrue("Paper Home must preserve HomeUiLayoutMountProof", paperHome.contains("HomeUiLayoutMountProof("))
        assertTrue("Paper Home must preserve PendingInteractionHomeBanner", paperHome.contains("PendingInteractionHomeBanner("))
        assertTrue("Paper Home must preserve JournalHomeSessionsCard", paperHome.contains("JournalHomeSessionsCard("))
        assertFalse("Paper Home must remain 0 LocalPaperJournal.current", paperHome.contains("LocalPaperJournal.current"))
        assertFalse("Paper Home must remain strictly 0 LiquidGlass / GlassProbe calls", glassCallRegex.containsMatchIn(paperHome))
        assertFalse("Paper Home must never use surfaceVariant", paperHome.contains("surfaceVariant"))
        assertFalse("Paper Home must never contain emoji icons", emojiRegex.containsMatchIn(paperHome))
    }
}
