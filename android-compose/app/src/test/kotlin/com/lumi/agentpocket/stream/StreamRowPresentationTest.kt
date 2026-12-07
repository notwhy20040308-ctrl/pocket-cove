package com.lumi.agentpocket

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.StreamRowEdge.Bottom
import com.lumi.agentpocket.StreamRowEdge.Top
import com.lumi.agentpocket.StreamPolicy.Actions
import com.lumi.agentpocket.StreamPolicy.Form
import com.lumi.agentpocket.StreamPolicy.Metadata
import com.lumi.agentpocket.StreamPolicy.Process
import com.lumi.agentpocket.StreamPolicy.Rhythm
import com.lumi.agentpocket.StreamingRenderPacer.PacePreset
import org.junit.Assert.*
import org.junit.Test

class StreamRowPresentationTest {
    @Test fun hostNoticeRemainsVisibleWhenTheReaderHidesOptionalChrome() {
        val row = StreamRowPresentation(StreamPolicy(metadata = StreamPolicy.Metadata.TRAILING),
            isUser = false, reading = true, canViewProcess = true, requiredMetadata = true)
        assertEquals(StreamRowEdge.Bottom, row.metadataEdge(StreamRowEdge.Top))
        assertNull(row.menuEdge)
    }

    @Test
    fun nativeKeepsSkinMetadataAndProcessPlacement() {
        val row = row(StreamPolicy.Native)
        assertEquals(Top, row.metadataEdge(Top))
        assertEquals(Bottom, row.metadataEdge(Bottom))
        assertNull(row.menuEdge)
        assertNull(row.processEdge(nativeDetail = false))
        assertEquals(Bottom, row.processEdge(nativeDetail = true))
        assertFalse(row.detailReplacesToggle)
        assertEquals(Alignment.End, row.alignment(Alignment.End))
        val nativePadding = PaddingValues(14.dp, 12.dp)
        assertEquals(nativePadding, row.padding(nativePadding))
    }

    @Test
    fun metadataAndActionsCanMoveIndependentlyOfNativePlacement() {
        val leading = row(StreamPolicy(metadata = Metadata.LEADING, actions = Actions.FOOTER))
        assertEquals(Top, leading.metadataEdge(Bottom))
        assertEquals(Bottom, leading.menuEdge)
        val trailing = row(StreamPolicy(metadata = Metadata.TRAILING, actions = Actions.HEADER))
        assertEquals(Bottom, trailing.metadataEdge(Top))
        assertEquals(Top, trailing.menuEdge)
        assertEquals(Top, trailing.processEdge(nativeDetail = true))
    }

    @Test
    fun detailUsesHostEligibilityAndExplicitActionEdge() {
        val policy = StreamPolicy(process = Process.DETAIL, actions = Actions.HEADER)
        val eligible = row(policy)
        assertTrue(eligible.detailReplacesToggle)
        assertEquals(Top, eligible.processEdge(nativeDetail = false))
        val ineligible = row(policy, canViewProcess = false)
        assertFalse(ineligible.detailReplacesToggle)
        assertNull(ineligible.processEdge(nativeDetail = true))
        assertEquals(Top, ineligible.menuEdge)
        val reading = row(policy, reading = true)
        assertNull(reading.metadataEdge(Top))
        assertNull(reading.menuEdge)
        assertNull(reading.processEdge(nativeDetail = true))
    }

    @Test
    fun conversationSplitsRolesWhereReaderCentersAndTerminalCompacts() {
        assertEquals(Alignment.End, row(StreamPolicy(form = Form.BUBBLES), user = true).alignment(Alignment.Start))
        assertEquals(Alignment.Start, row(StreamPolicy(form = Form.BUBBLES)).alignment(Alignment.End))
        assertEquals(Alignment.CenterHorizontally, row(StreamPolicy(form = Form.READER)).alignment(Alignment.End))
        assertEquals(Alignment.Start, row(StreamPolicy(form = Form.JOURNAL), user = true).alignment(Alignment.End))
        val terminal = row(StreamPolicy(form = Form.TERMINAL), user = true)
        assertEquals(Alignment.Start, terminal.alignment(Alignment.End))
        assertEquals(4.dp, terminal.padding(PaddingValues(12.dp)).calculateTopPadding())
    }

    @Test
    fun paperRowSurfacesStayGlassFreeAcrossFormsAndLegacyStyles() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (form in Form.entries) {
                for (night in listOf(false, true)) {
                    for (style in ChatPackBubbleStyle.entries + listOf(null)) {
                        row(StreamPolicy(form = form), user = true).shapedSurface(
                            native = JournalChatSurfaces,
                            bubbleStyle = style,
                            shape = RoundedCornerShape(18.dp),
                            night = night,
                            accent = JournalPaper.margin(night),
                            ink = JournalPaper.ink(night),
                            highlighted = true,
                            packInk = null,
                        )
                    }
                }
            }
            assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    @Test
    fun rhythmKeepsNativePresetAndExplicitSmoothDrainsLiveFinalOnly() {
        assertEquals(StreamRevealMode.Immediate, plan(Rhythm.NATIVE, preset = PacePreset.RAW).mode)
        assertEquals(StreamRevealMode.Smooth, plan(Rhythm.NATIVE).mode)
        assertEquals(StreamRevealMode.Immediate, plan(Rhythm.NATIVE, status = "final", observed = true).mode)
        assertEquals(StreamRevealMode.Immediate, plan(Rhythm.INSTANT).mode)
        val smooth = plan(Rhythm.SMOOTH, preset = PacePreset.RAW)
        assertEquals(StreamRevealMode.Smooth, smooth.mode)
        assertEquals(PacePreset.BALANCED, smooth.preset)
        val finishing = plan(Rhythm.SMOOTH, status = "final", observed = true)
        assertEquals(StreamRevealMode.Smooth, finishing.mode)
        assertTrue(finishing.finishing)
        assertEquals(StreamRevealMode.Immediate, plan(Rhythm.SMOOTH, status = "final").mode)
        assertEquals(StreamRevealMode.Fade, plan(Rhythm.FADE).mode)
        assertEquals(StreamRevealMode.Immediate, plan(Rhythm.FADE, status = "final", observed = true).mode)
    }

    @Test
    fun reducedMotionHistoryAndUserInputUseImmediateText() {
        for (rhythm in Rhythm.entries) {
            assertEquals(StreamRevealMode.Immediate, plan(rhythm, reduceMotion = true).mode)
            assertEquals(StreamRevealMode.Immediate, plan(rhythm, canStreamLive = false).mode)
            assertEquals(StreamRevealMode.Immediate, plan(rhythm, user = true).mode)
        }
    }

    @Test
    fun freezeHoldsCommittedTextAcrossNewChunksFinalTextAndSourceReplacement() {
        val visible = StreamVisibleText("起")
        val partial = visible.resolve("起🙂草", revealedCount = 2, frozen = false)
        assertEquals("起", partial)
        visible.commit(visible.resolve("起🙂草", revealedCount = 3, frozen = false))
        assertEquals("起🙂", visible.resolve("起🙂草完成", revealedCount = 6, frozen = true))
        assertEquals("起🙂", visible.resolve("修订", revealedCount = 2, frozen = true))
        assertEquals("修订", visible.resolve("修订", revealedCount = 2, frozen = false))
    }

    private fun row(
        policy: StreamPolicy,
        user: Boolean = false,
        reading: Boolean = false,
        canViewProcess: Boolean = !user,
    ) = StreamRowPresentation(policy, user, reading, canViewProcess)

    private fun plan(
        rhythm: Rhythm,
        preset: PacePreset = PacePreset.BALANCED,
        status: String = "streaming",
        observed: Boolean = false,
        user: Boolean = false,
        canStreamLive: Boolean = true,
        reduceMotion: Boolean = false,
    ) = StreamRevealPlan.resolve(rhythm, preset, status, user, canStreamLive, observed, reduceMotion)
}
