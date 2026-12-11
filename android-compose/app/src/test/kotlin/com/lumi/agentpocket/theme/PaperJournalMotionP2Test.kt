package com.lumi.agentpocket

import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.Modifier
import org.junit.Assert.*
import org.junit.Test
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class PaperJournalMotionP2Test {
    @Test fun creaseSharesTheHeightClockAndClearsAtBothEnds() {
        for (opening in listOf(true, false)) {
            val duration = if (opening) 220 else 200
            val trace = (0..duration).map { PaperMotion.crease(it.toFloat(), opening) }
            assertEquals(0f, trace.first(), 0f)
            assertEquals(0f, trace.last(), 0f)
            assertTrue(trace.all { it in 0f..1f })
            assertTrue(trace.max() > 0f)
            assertSinglePeak(trace)
        }
    }

    @Test fun reversalFromPartialHeightKeepsTheVisibleHeaderPinned() {
        val viewport = ReverseStreamExpandCompensation.ViewportMetrics(1560f, 240f, 1230f, false, 4, 127)
        val bounds = ReverseStreamExpandCompensation.CardBoundsInViewport(400f, 591f)
        val ratio = ReverseStreamExpandCompensation.computeCollapseCompensationRatio(
            191, bounds, viewport, CollapseAnchorMode.KEEP_TOP
        )
        var applied = 0
        for (height in listOf(191, 185, 153, 64, 9, 0)) {
            val change = height - 191
            applied += ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(change, ratio, applied)
            assertEquals("header drift at height $height", 0, change - applied)
        }
    }

    private fun assertSinglePeak(trace: List<Float>) {
        val peak = trace.indices.maxBy { trace[it] }
        assertTrue(peak > 0 && peak < trace.lastIndex)
        assertTrue(trace.take(peak + 1).zipWithNext().all { (a, b) -> a <= b })
        assertTrue(trace.drop(peak).zipWithNext().all { (a, b) -> a >= b })
    }

    @Test fun inkBuildsToOneImpressionThenSettlesAtLighterCoverage() {
        val duration = PaperMotion.stampDuration
        val trace = (0..duration).map { PaperMotion.ink(it.toFloat() / duration) }
        assertEquals(0f, trace.first(), 0f)
        assertSinglePeak(trace)
        assertTrue(trace.last() > 0f && trace.last() < trace.max())
    }

    @Test fun onlyObservedFinalTransitionPrints() {
        val session = PaperPrintObservation("streaming")
        assertFalse(session.update("streaming", ::printsFinalReply))
        assertTrue(session.update("final", ::printsFinalReply))
        assertFalse(session.update("final", ::printsFinalReply))
        assertFalse(PaperPrintObservation("final").update("final", ::printsFinalReply))
        assertFalse(session.update("running", ::printsFinalReply))
        assertFalse(session.update("cancelled", ::printsFinalReply))
    }

    @Test fun ribbonTravelResistsSymmetricallyAndCommitsByFingerDistance() {
        val slide = TargetBasedAnimation(PaperMotion.ribbonSpring, Float.VectorConverter, 720f, 0f)
        var previous = 720f
        for (ms in 0..(slide.durationNanos / 1_000_000L)) {
            val x = slide.getValueFromNanos(ms * 1_000_000L)
            assertTrue("visible rebound at $ms ms", x >= -.5f && x <= previous + .5f)
            previous = x
        }
        assertEquals(0f, slide.getValueFromNanos(slide.durationNanos), .5f)
        for (sign in listOf(-1f, 1f)) {
            assertEquals(sign * 10f, PaperMotion.drag(sign * 10f, 100f), .0001f)
            val visible = sign * PaperMotion.drag(sign * 101f, 100f)
            assertTrue(visible > 10f && visible < 101f)
            assertNotEquals(ChromeTuckSide.NONE, resolveChromeTuckTarget(ChromeTuckSide.NONE, sign * 101f, 0f, 100f, 520f))
        }
    }

    @Test fun foldAndStationeryModifiersLeaveTheGlassProbeSilent() {
        val hits = mutableListOf<String>()
        val saved = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                Modifier.journalCard(night).paperFoldLine(night) { 1f }
                Modifier.journalStamp(night, resolvePaperUiSkinTokens(night = night, palette = "mint").colors.sealAccent, true)
            }
            assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = saved
        }
    }
}
