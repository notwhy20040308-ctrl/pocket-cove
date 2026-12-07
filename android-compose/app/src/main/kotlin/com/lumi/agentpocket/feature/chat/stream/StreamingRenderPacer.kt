package com.lumi.agentpocket

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Perceptual adaptive pacing engine for AI streaming text on mobile.
 *
 * Decouples UI reveal cadence from erratic upstream token/chunk bursts:
 * - Small deltas glide evenly at the chosen preset's comfortable reading speed.
 * - Large bursts ramp up smoothly via backlog-proportional catch-up instead of snapping 15 lines at once.
 * - Surrogate pairs (emoji) and inline Markdown syntax markers are respected so frames never flicker.
 */
object StreamingRenderPacer {

    enum class PacePreset(
        val wire: String,
        val label: String,
        val summary: String,
        val baseCps: Double,
        val catchupGain: Double,
        val maxCps: Double,
        val finalCatchupCps: Double
    ) {
        GENTLE(
            wire = "gentle",
            label = "舒缓",
            summary = "匀速跟读 · 约 32 字/秒",
            baseCps = 32.0,
            catchupGain = 1.6,
            maxCps = 220.0,
            finalCatchupCps = 320.0
        ),
        BALANCED(
            wire = "balanced",
            label = "自然",
            summary = "平滑自适应 · 推荐",
            baseCps = 62.0,
            catchupGain = 2.6,
            maxCps = 420.0,
            finalCatchupCps = 640.0
        ),
        FAST(
            wire = "fast",
            label = "疾速",
            summary = "高响应跟进 · 约 130 字/秒",
            baseCps = 130.0,
            catchupGain = 4.2,
            maxCps = 820.0,
            finalCatchupCps = 1200.0
        ),
        RAW(
            wire = "raw",
            label = "原速",
            summary = "直接同步原始流输出",
            baseCps = Double.POSITIVE_INFINITY,
            catchupGain = 0.0,
            maxCps = Double.POSITIVE_INFINITY,
            finalCatchupCps = Double.POSITIVE_INFINITY
        );

        companion object {
            fun parse(raw: String?): PacePreset {
                val norm = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
                return entries.firstOrNull { it.wire == norm } ?: BALANCED
            }
        }
    }

    /**
     * Computes how many characters to reveal in a single animation frame (`dtMs`) given the
     * current unrevealed `backlogChars`, `preset`, and whether the server has already finalized the turn.
     */
    fun computeFrameAdvance(
        preset: PacePreset,
        backlogChars: Int,
        dtMs: Long,
        isFinal: Boolean,
        fractionalCarry: Double = 0.0
    ): Pair<Int, Double> {
        if (backlogChars <= 0) return 0 to 0.0
        if (preset == PacePreset.RAW || dtMs <= 0L) {
            return if (preset == PacePreset.RAW) backlogChars to 0.0 else 0 to fractionalCarry
        }

        // If finalized and backlog is very large (> 650 chars, e.g. app woke up from background),
        // snap cleanly rather than forcing the user to wait seconds for an already-finished reply.
        if (isFinal && backlogChars > 650) {
            return backlogChars to 0.0
        }

        val clampedDtSec = (dtMs.coerceIn(4L, 120L)) / 1000.0
        val effectiveCps = if (isFinal) {
            max(preset.finalCatchupCps, backlogChars * 3.8)
        } else {
            val adaptive = preset.baseCps + max(0, backlogChars - 18) * preset.catchupGain
            min(preset.maxCps, max(preset.baseCps, adaptive))
        }

        val exact = fractionalCarry + effectiveCps * clampedDtSec
        val whole = exact.toInt().coerceIn(0, backlogChars)
        val nextCarry = if (whole >= backlogChars) 0.0 else (exact - whole)
        return whole to nextCarry
    }

    /**
     * Advances `currentIndex` by approximately `stepChars` inside `fullText` without splitting
     * UTF-16 surrogate pairs (emoji) or stranding the first char of a 2-char Markdown token (`**`, `~~`, `` `` ``).
     */
    fun advanceSafeIndex(fullText: String, currentIndex: Int, stepChars: Int): Int {
        val len = fullText.length
        if (len == 0) return 0
        val start = currentIndex.coerceIn(0, len)
        if (stepChars <= 0 || start >= len) return start

        var next = (start + stepChars).coerceAtMost(len)

        // Never split a UTF-16 surrogate pair
        if (next < len && Character.isHighSurrogate(fullText[next - 1]) && Character.isLowSurrogate(fullText[next])) {
            next++
        }

        // Avoid slicing right inside a repeated Markdown delimiter run (e.g. `**`, `###`, ```` ``` ````)
        if (next < len) {
            val prev = fullText[next - 1]
            if (prev == '*' || prev == '_' || prev == '~' || prev == '`' || prev == '#') {
                var runEnd = next
                var guard = 0
                while (runEnd < len && fullText[runEnd] == prev && guard < 4) {
                    runEnd++
                    guard++
                }
                next = runEnd
            }
        }

        // If we are revealing an ASCII word mid-word and the word ends within 3 chars, include it cleanly
        if (next < len && fullText[next - 1].isAsciiWordChar() && fullText[next].isAsciiWordChar()) {
            var wordEnd = next
            while (wordEnd < len && wordEnd - next < 3 && fullText[wordEnd].isAsciiWordChar()) {
                wordEnd++
            }
            if (wordEnd < len && !fullText[wordEnd].isAsciiWordChar()) {
                next = wordEnd
            }
        }

        return next.coerceAtMost(len)
    }

    private fun Char.isAsciiWordChar(): Boolean =
        (this in 'a'..'z') || (this in 'A'..'Z') || (this in '0'..'9')

    /**
     * Decides whether a message should be smoothly paced (true) or displayed immediately (false).
     * Historical messages loaded already in `final` state must NEVER replay typewriter animation.
     */
    fun shouldPaceMessage(
        isUser: Boolean,
        status: String,
        preset: PacePreset,
        wasObservedStreaming: Boolean
    ): Boolean {
        if (isUser || preset == PacePreset.RAW) return false
        return status == "streaming" || wasObservedStreaming
    }
}

internal enum class StreamRevealMode { Immediate, Smooth, Fade }

internal data class StreamRevealPlan(
    val mode: StreamRevealMode,
    val preset: StreamingRenderPacer.PacePreset,
    val finishing: Boolean = false,
) {
    companion object {
        fun resolve(
            rhythm: StreamPolicy.Rhythm,
            preset: StreamingRenderPacer.PacePreset,
            status: String,
            isUser: Boolean,
            canStreamLive: Boolean,
            observedStreaming: Boolean,
            reduceMotion: Boolean,
        ): StreamRevealPlan {
            val immediate = StreamRevealPlan(StreamRevealMode.Immediate, preset)
            if (isUser || !canStreamLive || reduceMotion) return immediate
            val live = status == "streaming"
            return when (rhythm) {
                StreamPolicy.Rhythm.NATIVE -> if (live && preset != StreamingRenderPacer.PacePreset.RAW) {
                    StreamRevealPlan(StreamRevealMode.Smooth, preset)
                } else immediate
                StreamPolicy.Rhythm.INSTANT -> immediate
                StreamPolicy.Rhythm.SMOOTH -> {
                    val finishing = status == "final" && observedStreaming
                    if (live || finishing) {
                        val resolvedPreset = if (preset == StreamingRenderPacer.PacePreset.RAW) {
                            StreamingRenderPacer.PacePreset.BALANCED
                        } else preset
                        StreamRevealPlan(StreamRevealMode.Smooth, resolvedPreset, finishing)
                    } else immediate
                }
                StreamPolicy.Rhythm.FADE -> if (live) StreamRevealPlan(StreamRevealMode.Fade, preset) else immediate
            }
        }
    }
}

internal fun streamRevealBoundary(text: String, count: Int): Int {
    val boundary = count.coerceIn(0, text.length)
    return if (boundary in 1 until text.length &&
        Character.isHighSurrogate(text[boundary - 1]) && Character.isLowSurrogate(text[boundary])
    ) boundary - 1 else boundary
}

/** The frozen view retains the last committed text even when the source is replaced. */
internal class StreamVisibleText(initial: String) {
    private var committed = initial

    fun resolve(source: String, revealedCount: Int, frozen: Boolean): String =
        if (frozen) committed else source.take(streamRevealBoundary(source, revealedCount))

    fun commit(text: String) {
        committed = text
    }
}
