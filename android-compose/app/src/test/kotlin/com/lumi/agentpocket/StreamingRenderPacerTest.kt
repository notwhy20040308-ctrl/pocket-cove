package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingRenderPacerTest {

    @Test
    fun presetParseDefaultsToBalancedAndRecognizesAllPresets() {
        assertEquals(StreamingRenderPacer.PacePreset.BALANCED, StreamingRenderPacer.PacePreset.parse(null))
        assertEquals(StreamingRenderPacer.PacePreset.BALANCED, StreamingRenderPacer.PacePreset.parse("unknown"))
        assertEquals(StreamingRenderPacer.PacePreset.GENTLE, StreamingRenderPacer.PacePreset.parse("gentle"))
        assertEquals(StreamingRenderPacer.PacePreset.FAST, StreamingRenderPacer.PacePreset.parse("FAST"))
        assertEquals(StreamingRenderPacer.PacePreset.RAW, StreamingRenderPacer.PacePreset.parse("raw"))
    }

    @Test
    fun adaptivePacingRampsUpSmoothlyOnLargeBurstsWithoutInstantSnap() {
        val (smallStep, _) = StreamingRenderPacer.computeFrameAdvance(
            preset = StreamingRenderPacer.PacePreset.BALANCED,
            backlogChars = 12,
            dtMs = 16L,
            isFinal = false
        )
        val (burstStep, _) = StreamingRenderPacer.computeFrameAdvance(
            preset = StreamingRenderPacer.PacePreset.BALANCED,
            backlogChars = 240,
            dtMs = 16L,
            isFinal = false
        )
        assertTrue("Small backlog should glide gently (step=$smallStep)", smallStep in 0..2)
        assertTrue("Large burst should accelerate smoothly above small backlog ($burstStep > $smallStep)", burstStep > smallStep)
        assertTrue("Large burst must not dump all 240 chars in a single 16ms frame ($burstStep)", burstStep < 20)
    }

    @Test
    fun rawPresetPassesThroughImmediatelyAndFinalSnapsHugeBacklog() {
        val (rawStep, rawCarry) = StreamingRenderPacer.computeFrameAdvance(
            preset = StreamingRenderPacer.PacePreset.RAW,
            backlogChars = 320,
            dtMs = 16L,
            isFinal = false
        )
        assertEquals(320, rawStep)
        assertEquals(0.0, rawCarry, 0.0001)

        val (finalHuge, _) = StreamingRenderPacer.computeFrameAdvance(
            preset = StreamingRenderPacer.PacePreset.BALANCED,
            backlogChars = 900,
            dtMs = 16L,
            isFinal = true
        )
        assertEquals(900, finalHuge)
    }

    @Test
    fun advanceSafeIndexPreservesEmojiSurrogatePairsAndMarkdownMarkers() {
        val emojiText = "你好🚀世界"
        // Index 2 is high surrogate of 🚀 (length 2 UTF-16 code units)
        val afterEmoji = StreamingRenderPacer.advanceSafeIndex(emojiText, 2, 1)
        assertEquals("你好🚀", emojiText.substring(0, afterEmoji))

        val boldText = "这是**加粗**文本"
        // Stepping 1 char into "**" should consume the whole "**" delimiter cleanly
        val afterStars = StreamingRenderPacer.advanceSafeIndex(boldText, 2, 1)
        assertEquals("这是**", boldText.substring(0, afterStars))
    }

    @Test
    fun historicalFinalMessagesNeverReplayTypewriterAnimation() {
        assertFalse(
            StreamingRenderPacer.shouldPaceMessage(
                isUser = false,
                status = "final",
                preset = StreamingRenderPacer.PacePreset.BALANCED,
                wasObservedStreaming = false
            )
        )
        assertTrue(
            StreamingRenderPacer.shouldPaceMessage(
                isUser = false,
                status = "streaming",
                preset = StreamingRenderPacer.PacePreset.BALANCED,
                wasObservedStreaming = false
            )
        )
        assertTrue(
            StreamingRenderPacer.shouldPaceMessage(
                isUser = false,
                status = "final",
                preset = StreamingRenderPacer.PacePreset.BALANCED,
                wasObservedStreaming = true
            )
        )
        assertFalse(
            StreamingRenderPacer.shouldPaceMessage(
                isUser = true,
                status = "streaming",
                preset = StreamingRenderPacer.PacePreset.BALANCED,
                wasObservedStreaming = true
            )
        )
    }
}
