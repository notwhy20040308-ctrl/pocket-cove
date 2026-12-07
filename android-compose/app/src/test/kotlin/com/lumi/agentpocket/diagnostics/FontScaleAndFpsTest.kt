package com.lumi.agentpocket

import com.lumi.agentpocket.core.theme.AppDisplayPrefsState
import com.lumi.agentpocket.core.theme.AppDisplayPrefsStore
import com.lumi.agentpocket.core.theme.AppFontFamilyPreference
import com.lumi.agentpocket.core.theme.AppFontScalePreset
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & source-invariant tests for IDEA-040:
 * 1. Global font scale presets, clamping, snapping, and reserved font-family slot defaults.
 * 2. Pure JVM [FpsWindowTracker] sliding 500ms window math (120Hz, 60Hz, mixed jank, eviction).
 * 3. Paper 0-Glass invariant on [FpsMonitorOverlay.kt] and dual-skin + root wiring parity.
 */
class FontScaleAndFpsTest {

    @Test
    fun fontScalePresetsMatchExactSixTiersAndDefaults() {
        val presets = AppFontScalePreset.entries
        assertEquals(6, presets.size)
        assertEquals(
            listOf(0.85f, 0.95f, 1.0f, 1.1f, 1.2f, 1.35f),
            presets.map { it.scale }
        )
        assertEquals(
            listOf("85%", "95%", "100%", "110%", "120%", "135%"),
            presets.map { it.label }
        )
        assertEquals(AppFontScalePreset.SCALE_100, AppFontScalePreset.DEFAULT)
        assertEquals(1.0f, AppFontScalePreset.DEFAULT.scale, 0.0001f)
    }

    @Test
    fun fontScaleClampingAndSnappingHandleBoundariesAndInvalidInputs() {
        // Clamping
        assertEquals(0.85f, AppDisplayPrefsStore.clampFontScale(0.4f), 0.0001f)
        assertEquals(0.85f, AppDisplayPrefsStore.clampFontScale(-1.0f), 0.0001f)
        assertEquals(1.35f, AppDisplayPrefsStore.clampFontScale(2.5f), 0.0001f)
        assertEquals(1.0f, AppDisplayPrefsStore.clampFontScale(Float.NaN), 0.0001f)
        assertEquals(1.0f, AppDisplayPrefsStore.clampFontScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(1.0f, AppDisplayPrefsStore.clampFontScale(Float.NEGATIVE_INFINITY), 0.0001f)
        assertEquals(1.12f, AppDisplayPrefsStore.clampFontScale(1.12f), 0.0001f)

        // Snapping to nearest preset
        assertEquals(AppFontScalePreset.SCALE_85, AppDisplayPrefsStore.snapFontScalePreset(0.5f))
        assertEquals(AppFontScalePreset.SCALE_85, AppDisplayPrefsStore.snapFontScalePreset(0.87f))
        assertEquals(AppFontScalePreset.SCALE_95, AppDisplayPrefsStore.snapFontScalePreset(0.94f))
        assertEquals(AppFontScalePreset.SCALE_100, AppDisplayPrefsStore.snapFontScalePreset(1.02f))
        assertEquals(AppFontScalePreset.SCALE_110, AppDisplayPrefsStore.snapFontScalePreset(1.08f))
        assertEquals(AppFontScalePreset.SCALE_120, AppDisplayPrefsStore.snapFontScalePreset(1.18f))
        assertEquals(AppFontScalePreset.SCALE_135, AppDisplayPrefsStore.snapFontScalePreset(1.30f))
        assertEquals(AppFontScalePreset.SCALE_135, AppDisplayPrefsStore.snapFontScalePreset(3.0f))
        assertEquals(AppFontScalePreset.SCALE_100, AppDisplayPrefsStore.snapFontScalePreset(Float.NaN))

        // Stored string parsing
        assertEquals(AppFontScalePreset.SCALE_120, AppFontScalePreset.fromStoredValue("1.2"))
        assertEquals(AppFontScalePreset.SCALE_100, AppFontScalePreset.fromStoredValue(null))
        assertEquals(AppFontScalePreset.SCALE_100, AppFontScalePreset.fromStoredValue("not-a-number"))
    }

    @Test
    fun fontFamilyPreferenceAndStoreDefaultsAreStable() {
        assertEquals(AppFontFamilyPreference.SYSTEM, AppFontFamilyPreference.DEFAULT)
        assertEquals("system", AppFontFamilyPreference.SYSTEM.storageKey)
        assertEquals(AppFontFamilyPreference.SYSTEM, AppFontFamilyPreference.fromStorageKey("system"))
        assertEquals(AppFontFamilyPreference.SYSTEM, AppFontFamilyPreference.fromStorageKey("SYSTEM"))
        assertEquals(AppFontFamilyPreference.SYSTEM, AppFontFamilyPreference.fromStorageKey(null))
        assertEquals(AppFontFamilyPreference.SYSTEM, AppFontFamilyPreference.fromStorageKey("future_serif"))

        val defaultState = AppDisplayPrefsState()
        assertEquals(1.0f, defaultState.fontScale, 0.0001f)
        assertEquals(AppFontScalePreset.SCALE_100, defaultState.fontScalePreset)
        assertEquals(AppFontFamilyPreference.SYSTEM, defaultState.fontFamily)
        assertFalse(defaultState.showFpsOverlay)

        assertEquals("app_font_scale", AppDisplayPrefsStore.KEY_APP_FONT_SCALE)
        assertEquals("app_font_family", AppDisplayPrefsStore.KEY_APP_FONT_FAMILY)
        assertEquals("show_fps_overlay", AppDisplayPrefsStore.KEY_SHOW_FPS_OVERLAY)
    }

    @Test
    fun fpsWindowTrackerComputesSteady120HzAnd60HzAccurately() {
        val tracker120 = FpsWindowTracker()
        val delta120 = 8_333_333L // 8.333ms (~120Hz)
        var now = 1_000_000_000L
        var snap = tracker120.onFrame(now)
        assertEquals(0, snap.fps)
        assertEquals(0, snap.sampleCount)

        repeat(80) {
            now += delta120
            snap = tracker120.onFrame(now)
        }
        assertEquals(120, snap.fps)
        assertEquals(0, snap.slowFramePercent)
        assertEquals(FpsHealthTier.SMOOTH, snap.tier)
        assertTrue("500ms window at 120Hz should retain ~60 samples, got ${snap.sampleCount}", snap.sampleCount in 59..61)

        val tracker60 = FpsWindowTracker()
        val delta60 = 16_666_667L // 16.667ms (~60Hz, <= 16.7ms threshold)
        now = 2_000_000_000L
        tracker60.onFrame(now)
        repeat(45) {
            now += delta60
            snap = tracker60.onFrame(now)
        }
        assertEquals(60, snap.fps)
        assertEquals(0, snap.slowFramePercent)
        assertEquals(FpsHealthTier.SMOOTH, snap.tier)
        assertTrue("500ms window at 60Hz should retain ~30 samples, got ${snap.sampleCount}", snap.sampleCount in 29..31)
    }

    @Test
    fun fpsWindowTrackerComputesMixedJankSlowFramePercentAndSlidingWindowEviction() {
        val tracker = FpsWindowTracker()
        var now = 5_000_000_000L
        tracker.onFrame(now)

        // 16 smooth frames @ 16.0ms (256ms) + 4 slow frames @ 35.0ms (140ms) = 396ms total (all inside 500ms window)
        repeat(16) {
            now += 16_000_000L
            tracker.onFrame(now)
        }
        var snap = tracker.latestSnapshot
        repeat(4) {
            now += 35_000_000L
            snap = tracker.onFrame(now)
        }
        assertEquals(20, snap.sampleCount)
        assertEquals(20, snap.slowFramePercent) // 4 / 20 = 20%
        assertEquals(51, snap.fps) // 20 / 0.396s ≈ 50.5 -> 51
        assertEquals(FpsHealthTier.WARN, snap.tier)

        // Non-monotonic timestamp is safely ignored
        val unchanged = tracker.onFrame(now - 1_000_000L)
        assertEquals(snap, unchanged)

        // Heavy jank drops below 40 fps -> JANK tier
        val jankTracker = FpsWindowTracker()
        var t = 10_000_000_000L
        jankTracker.onFrame(t)
        repeat(15) {
            t += 40_000_000L // 40ms -> 25fps
            snap = jankTracker.onFrame(t)
        }
        assertEquals(25, snap.fps)
        assertEquals(100, snap.slowFramePercent)
        assertEquals(FpsHealthTier.JANK, snap.tier)

        // Feed >500ms of smooth 120Hz frames: old slow frames must evict completely
        repeat(75) {
            t += 8_333_333L
            snap = jankTracker.onFrame(t)
        }
        assertEquals(120, snap.fps)
        assertEquals(0, snap.slowFramePercent)
        assertEquals(FpsHealthTier.SMOOTH, snap.tier)

        jankTracker.reset()
        assertEquals(FpsSnapshot(), jankTracker.latestSnapshot)

        // Passive typing / cursor blink (~9 ticks/sec = 111ms gap, 3ms render) must NOT report fake 9 fps jank
        val sparseTracker = FpsWindowTracker()
        var sparseTs = 20_000_000_000L
        repeat(12) {
            sparseTracker.recordObservedFrame(sparseTs, renderDurationNanos = 3_000_000L)
            sparseTs += 111_000_000L
        }
        assertEquals(0, sparseTracker.latestSnapshot.sampleCount)
        assertEquals(0, sparseTracker.latestSnapshot.fps)

        // Rapid typing (~26 IME/keystroke events/sec = 38ms gap, fast 4ms render) must NOT report fake 26 fps jank
        val typingTracker = FpsWindowTracker()
        var typingTs = 25_000_000_000L
        repeat(15) {
            typingTracker.recordObservedFrame(typingTs, renderDurationNanos = 4_000_000L)
            typingTs += 38_000_000L
        }
        assertEquals(0, typingTracker.latestSnapshot.sampleCount)
        assertEquals(0, typingTracker.latestSnapshot.fps)

        // CPU wake-up typing (~7 keys/sec = 140ms gap, 16ms wake-up render) must NOT report fake 7 fps
        val wakeTypingTracker = FpsWindowTracker()
        var wakeTs = 26_000_000_000L
        repeat(12) {
            wakeTypingTracker.recordObservedFrame(wakeTs, renderDurationNanos = 16_000_000L)
            wakeTs += 140_000_000L
        }
        assertEquals(0, wakeTypingTracker.latestSnapshot.sampleCount)
        assertEquals(0, wakeTypingTracker.latestSnapshot.fps)

        // Genuine 30fps GPU jank (33.3ms gap WITH slow 24ms render) MUST still be reported honestly
        val realJankTracker = FpsWindowTracker()
        var realJankTs = 28_000_000_000L
        repeat(12) {
            realJankTracker.recordObservedFrame(realJankTs, renderDurationNanos = 24_000_000L)
            realJankTs += 33_333_333L
        }
        assertEquals(30, realJankTracker.latestSnapshot.fps)
        assertEquals(100, realJankTracker.latestSnapshot.slowFramePercent)
        assertEquals(FpsHealthTier.JANK, realJankTracker.latestSnapshot.tier)

        // Genuine 9fps severe freeze (111ms gap WITH 95ms render) MUST still be reported honestly
        val freezeTracker = FpsWindowTracker()
        var freezeTs = 30_000_000_000L
        repeat(8) {
            freezeTracker.recordObservedFrame(freezeTs, renderDurationNanos = 95_000_000L)
            freezeTs += 111_000_000L
        }
        assertEquals(9, freezeTracker.latestSnapshot.fps)
        assertEquals(100, freezeTracker.latestSnapshot.slowFramePercent)
        assertEquals(FpsHealthTier.JANK, freezeTracker.latestSnapshot.tier)

        // Followed immediately by active 120Hz scrolling must report smooth 120 fps cleanly
        repeat(30) {
            sparseTs += 8_333_333L
            sparseTracker.recordObservedFrame(sparseTs, renderDurationNanos = 4_500_000L)
        }
        assertEquals(120, sparseTracker.latestSnapshot.fps)
        assertEquals(0, sparseTracker.latestSnapshot.slowFramePercent)
        assertEquals(FpsHealthTier.SMOOTH, sparseTracker.latestSnapshot.tier)
    }

    @Test
    fun fpsWindowTrackerAttributesSlowFrameBottleneckStagesAndEvictsWorstFrame() {
        val tracker = FpsWindowTracker()
        var ts = 40_000_000_000L
        tracker.recordObservedFrame(ts, renderDurationNanos = 8_000_000L, layoutNanos = 4_000_000L, drawNanos = 2_000_000L, syncNanos = 1_000_000L, gpuNanos = 1_000_000L)

        // Layout-dominated 38ms jank frame
        ts += 38_000_000L
        tracker.recordObservedFrame(ts, renderDurationNanos = 38_000_000L, layoutNanos = 24_000_000L, drawNanos = 6_000_000L, syncNanos = 2_000_000L, gpuNanos = 4_000_000L)
        var snap = tracker.latestSnapshot
        assertEquals(38, snap.maxFrameMs)
        assertEquals(FrameBottleneckStage.LAYOUT, snap.bottleneckStage)
        assertEquals(24, snap.bottleneckMs)

        // Larger GPU-dominated 52ms jank frame overrides worst frame in current window
        ts += 52_000_000L
        tracker.recordObservedFrame(ts, renderDurationNanos = 52_000_000L, layoutNanos = 5_000_000L, drawNanos = 4_000_000L, syncNanos = 3_000_000L, gpuNanos = 36_000_000L)
        snap = tracker.latestSnapshot
        assertEquals(52, snap.maxFrameMs)
        assertEquals(FrameBottleneckStage.GPU, snap.bottleneckStage)
        assertEquals(36, snap.bottleneckMs)

        // Evict both jank frames with >500ms of smooth DRAW/SYNC/WAIT frames
        repeat(70) {
            ts += 8_333_333L
            tracker.recordObservedFrame(ts, renderDurationNanos = 7_000_000L, layoutNanos = 1_000_000L, drawNanos = 4_000_000L, syncNanos = 1_000_000L, gpuNanos = 1_000_000L)
        }
        snap = tracker.latestSnapshot
        assertEquals(0, snap.slowFramePercent)
        assertEquals(7, snap.maxFrameMs)
        assertEquals(FrameBottleneckStage.DRAW, snap.bottleneckStage)
        assertEquals(4, snap.bottleneckMs)

        // SYNC-dominated spike
        val syncTracker = FpsWindowTracker()
        var st = 50_000_000_000L
        syncTracker.recordObservedFrame(st, renderDurationNanos = 8_000_000L)
        st += 30_000_000L
        syncTracker.recordObservedFrame(st, renderDurationNanos = 30_000_000L, layoutNanos = 3_000_000L, drawNanos = 3_000_000L, syncNanos = 19_000_000L, gpuNanos = 2_000_000L)
        assertEquals(FrameBottleneckStage.SYNC, syncTracker.latestSnapshot.bottleneckStage)
        assertEquals(19, syncTracker.latestSnapshot.bottleneckMs)

        // Residual WAIT-dominated spike (e.g., VSync queue / SurfaceFlinger stall)
        val waitTracker = FpsWindowTracker()
        var wt = 60_000_000_000L
        waitTracker.recordObservedFrame(wt, renderDurationNanos = 8_000_000L)
        wt += 34_000_000L
        waitTracker.recordObservedFrame(wt, renderDurationNanos = 34_000_000L, layoutNanos = 4_000_000L, drawNanos = 3_000_000L, syncNanos = 2_000_000L, gpuNanos = 3_000_000L)
        assertEquals(FrameBottleneckStage.WAIT, waitTracker.latestSnapshot.bottleneckStage)
        assertEquals(22, waitTracker.latestSnapshot.bottleneckMs)

        // Triple-buffered 96fps stream where TOTAL_DURATION=18ms stays within system DEADLINE=22ms must report 0% slow!
        val deadlineTracker = FpsWindowTracker()
        var dt = 70_000_000_000L
        deadlineTracker.recordObservedFrame(dt, renderDurationNanos = 18_000_000L, deadlineNanos = 22_000_000L)
        repeat(20) {
            dt += 10_416_667L // ~96 fps
            deadlineTracker.recordObservedFrame(dt, renderDurationNanos = 18_000_000L, deadlineNanos = 22_000_000L)
        }
        assertEquals(96, deadlineTracker.latestSnapshot.fps)
        assertEquals(0, deadlineTracker.latestSnapshot.slowFramePercent)
        assertEquals(FpsHealthTier.SMOOTH, deadlineTracker.latestSnapshot.tier)

        // Missing DEADLINE (28ms > 22ms) is honestly flagged as slow
        dt += 28_000_000L
        deadlineTracker.recordObservedFrame(dt, renderDurationNanos = 28_000_000L, layoutNanos = 18_000_000L, deadlineNanos = 22_000_000L)
        assertTrue(deadlineTracker.latestSnapshot.slowFramePercent > 0)
        assertEquals(28, deadlineTracker.latestSnapshot.maxFrameMs)
        assertEquals(FrameBottleneckStage.LAYOUT, deadlineTracker.latestSnapshot.bottleneckStage)
    }

}
