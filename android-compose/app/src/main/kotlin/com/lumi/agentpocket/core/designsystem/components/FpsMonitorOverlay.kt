package com.lumi.agentpocket

import android.os.Build
import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

enum class FpsHealthTier {
    SMOOTH,
    WARN,
    JANK
}

enum class FrameBottleneckStage {
    NONE,
    LAYOUT,
    DRAW,
    SYNC,
    GPU,
    WAIT
}

data class FpsSnapshot(
    val fps: Int = 0,
    val slowFramePercent: Int = 0,
    val sampleCount: Int = 0,
    val maxFrameMs: Int = 0,
    val bottleneckStage: FrameBottleneckStage = FrameBottleneckStage.NONE,
    val bottleneckMs: Int = 0
) {
    val tier: FpsHealthTier
        get() = when {
            fps >= FpsWindowTracker.SMOOTH_FPS_THRESHOLD -> FpsHealthTier.SMOOTH
            fps >= FpsWindowTracker.WARN_FPS_THRESHOLD -> FpsHealthTier.WARN
            else -> FpsHealthTier.JANK
        }
}

/**
 * Pure JVM sliding-window frame rate, slow-frame, and per-stage bottleneck tracker
 * (default 500ms window, >16.7ms slow threshold).
 * Uses primitive ring buffers to avoid per-frame object allocations during measurement.
 */
class FpsWindowTracker(
    windowMs: Long = DEFAULT_WINDOW_MS,
    slowFrameThresholdMs: Double = DEFAULT_SLOW_FRAME_THRESHOLD_MS
) {
    private val windowNanos: Long = (windowMs.coerceAtLeast(1L)) * NANOS_PER_MS
    private val slowThresholdNanos: Long = (slowFrameThresholdMs * NANOS_PER_MS.toDouble()).toLong()

    private var timestamps = LongArray(INITIAL_CAPACITY)
    private var deltas = LongArray(INITIAL_CAPACITY)
    private var durations = LongArray(INITIAL_CAPACITY)
    private var layoutDurations = LongArray(INITIAL_CAPACITY)
    private var drawDurations = LongArray(INITIAL_CAPACITY)
    private var syncDurations = LongArray(INITIAL_CAPACITY)
    private var gpuDurations = LongArray(INITIAL_CAPACITY)
    private var head = 0
    private var count = 0
    private var totalDeltaNanos = 0L
    private var slowSamples = BooleanArray(INITIAL_CAPACITY)
    private var slowCount = 0
    private var lastFrameNanos = NO_TIMESTAMP

    val latestSnapshot: FpsSnapshot
        get() {
            if (count == 0 || totalDeltaNanos == 0L) return FpsSnapshot()
            val fps = (count.toDouble() * NANOS_PER_SECOND / totalDeltaNanos)
                .roundToInt().coerceIn(0, MAX_REPORTED_FPS)
            val cap = timestamps.size
            var worstIdx = head
            var worstDurationNs = -1L
            for (i in 0 until count) {
                val idx = (head + i) % cap
                val d = durations[idx]
                if (d > worstDurationNs) {
                    worstDurationNs = d
                    worstIdx = idx
                }
            }
            val maxFrameMs = if (worstDurationNs > 0L) {
                (worstDurationNs.toDouble() / NANOS_PER_MS).roundToInt().coerceAtLeast(1)
            } else 0
            val lay = layoutDurations[worstIdx].coerceAtLeast(0L)
            val drw = drawDurations[worstIdx].coerceAtLeast(0L)
            val syn = syncDurations[worstIdx].coerceAtLeast(0L)
            val gpu = gpuDurations[worstIdx].coerceAtLeast(0L)
            val hasStages = lay > 0L || drw > 0L || syn > 0L || gpu > 0L
            var stage = FrameBottleneckStage.NONE
            var stageMs = 0
            if (hasStages && worstDurationNs > 0L) {
                val wait = (worstDurationNs - lay - drw - syn - gpu).coerceAtLeast(0L)
                var bestNs = lay
                stage = FrameBottleneckStage.LAYOUT
                if (drw > bestNs) {
                    bestNs = drw
                    stage = FrameBottleneckStage.DRAW
                }
                if (syn > bestNs) {
                    bestNs = syn
                    stage = FrameBottleneckStage.SYNC
                }
                if (gpu > bestNs) {
                    bestNs = gpu
                    stage = FrameBottleneckStage.GPU
                }
                if (wait > bestNs) {
                    bestNs = wait
                    stage = FrameBottleneckStage.WAIT
                }
                stageMs = (bestNs.toDouble() / NANOS_PER_MS).roundToInt().coerceAtLeast(1)
            }
            return FpsSnapshot(
                fps = fps,
                slowFramePercent = (slowCount * 100.0 / count).roundToInt(),
                sampleCount = count,
                maxFrameMs = maxFrameMs,
                bottleneckStage = stage,
                bottleneckMs = stageMs
            )
        }

    fun onFrame(frameTimeNanos: Long): FpsSnapshot {
        recordFrame(frameTimeNanos)
        return latestSnapshot
    }

    internal fun recordFrame(
        frameTimeNanos: Long,
        renderDurationNanos: Long = 0L,
        layoutNanos: Long = 0L,
        drawNanos: Long = 0L,
        syncNanos: Long = 0L,
        gpuNanos: Long = 0L,
        deadlineNanos: Long = 0L
    ) {
        if (lastFrameNanos != NO_TIMESTAMP && frameTimeNanos <= lastFrameNanos) return
        if (lastFrameNanos != NO_TIMESTAMP) {
            val delta = frameTimeNanos - lastFrameNanos
            val duration = if (renderDurationNanos > 0L) renderDurationNanos else delta
            val budgetNanos = if (deadlineNanos > 0L) deadlineNanos else slowThresholdNanos
            enqueue(
                timestampNanos = frameTimeNanos,
                deltaNanos = delta,
                durationNanos = duration,
                layoutNanos = layoutNanos.coerceAtLeast(0L),
                drawNanos = drawNanos.coerceAtLeast(0L),
                syncNanos = syncNanos.coerceAtLeast(0L),
                gpuNanos = gpuNanos.coerceAtLeast(0L),
                slow = duration > budgetNanos
            )
            evictExpired(frameTimeNanos - windowNanos)
        }
        lastFrameNanos = frameTimeNanos
    }

    /**
     * Records a passively observed frame from [Window.OnFrameMetricsAvailableListener].
     * When the wall-clock gap between two rendered frames exceeds both the idle gap floor
     * ([FAST_SPARSE_IDLE_GAP_NANOS] for fast `<= 8ms` frames or [SPARSE_IDLE_GAP_NANOS] otherwise)
     * and `2 * renderDurationNanos`, the app was genuinely idle waiting for user input (typing /
     * cursor blink / taps) rather than stalling the GPU — reset the burst anchor instead of
     * dividing sparse keystrokes by wall-clock time as fake low FPS.
     * Real jank (where `renderDurationNanos` fills most of `delta` or exceeds 8ms) is ALWAYS recorded honestly.
     */
    internal fun recordObservedFrame(
        frameTimeNanos: Long,
        renderDurationNanos: Long,
        layoutNanos: Long = 0L,
        drawNanos: Long = 0L,
        syncNanos: Long = 0L,
        gpuNanos: Long = 0L,
        deadlineNanos: Long = 0L
    ) {
        if (lastFrameNanos != NO_TIMESTAMP && frameTimeNanos <= lastFrameNanos) return
        if (lastFrameNanos != NO_TIMESTAMP && renderDurationNanos > 0L) {
            val delta = frameTimeNanos - lastFrameNanos
            val baseIdleGapNanos = if (renderDurationNanos <= FAST_IDLE_FRAME_RENDER_MAX_NANOS) {
                FAST_SPARSE_IDLE_GAP_NANOS
            } else {
                SPARSE_IDLE_GAP_NANOS
            }
            val idleGapThreshold = maxOf(baseIdleGapNanos, renderDurationNanos * 2L)
            if (delta > idleGapThreshold) {
                reset()
                lastFrameNanos = frameTimeNanos
                return
            }
        }
        recordFrame(
            frameTimeNanos = frameTimeNanos,
            renderDurationNanos = renderDurationNanos,
            layoutNanos = layoutNanos,
            drawNanos = drawNanos,
            syncNanos = syncNanos,
            gpuNanos = gpuNanos,
            deadlineNanos = deadlineNanos
        )
    }

    fun reset() {
        head = 0
        count = 0
        totalDeltaNanos = 0L
        slowCount = 0
        lastFrameNanos = NO_TIMESTAMP
    }

    private fun enqueue(
        timestampNanos: Long,
        deltaNanos: Long,
        durationNanos: Long,
        layoutNanos: Long,
        drawNanos: Long,
        syncNanos: Long,
        gpuNanos: Long,
        slow: Boolean
    ) {
        if (count == timestamps.size) {
            grow()
        }
        val tail = (head + count) % timestamps.size
        timestamps[tail] = timestampNanos
        deltas[tail] = deltaNanos
        durations[tail] = durationNanos
        layoutDurations[tail] = layoutNanos
        drawDurations[tail] = drawNanos
        syncDurations[tail] = syncNanos
        gpuDurations[tail] = gpuNanos
        slowSamples[tail] = slow
        count++
        totalDeltaNanos += deltaNanos
        if (slow) {
            slowCount++
        }
    }

    private fun evictExpired(cutoffNanos: Long) {
        while (count > 0 && timestamps[head] < cutoffNanos) {
            val evictedDelta = deltas[head]
            totalDeltaNanos -= evictedDelta
            if (slowSamples[head]) {
                slowCount--
            }
            head = (head + 1) % timestamps.size
            count--
        }
        if (count == 0) {
            totalDeltaNanos = 0L
            slowCount = 0
        }
    }

    private fun grow() {
        val oldCap = timestamps.size
        val newCap = oldCap * 2
        val newTimestamps = LongArray(newCap)
        val newDeltas = LongArray(newCap)
        val newDurations = LongArray(newCap)
        val newLayoutDurations = LongArray(newCap)
        val newDrawDurations = LongArray(newCap)
        val newSyncDurations = LongArray(newCap)
        val newGpuDurations = LongArray(newCap)
        val newSlowSamples = BooleanArray(newCap)
        for (i in 0 until count) {
            val src = (head + i) % oldCap
            newTimestamps[i] = timestamps[src]
            newDeltas[i] = deltas[src]
            newDurations[i] = durations[src]
            newLayoutDurations[i] = layoutDurations[src]
            newDrawDurations[i] = drawDurations[src]
            newSyncDurations[i] = syncDurations[src]
            newGpuDurations[i] = gpuDurations[src]
            newSlowSamples[i] = slowSamples[src]
        }
        timestamps = newTimestamps
        deltas = newDeltas
        durations = newDurations
        layoutDurations = newLayoutDurations
        drawDurations = newDrawDurations
        syncDurations = newSyncDurations
        gpuDurations = newGpuDurations
        slowSamples = newSlowSamples
        head = 0
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 500L
        const val DEFAULT_SLOW_FRAME_THRESHOLD_MS = 16.7
        const val SMOOTH_FPS_THRESHOLD = 55
        const val WARN_FPS_THRESHOLD = 40
        private const val INITIAL_CAPACITY = 256
        private const val MAX_REPORTED_FPS = 999
        private const val NANOS_PER_MS = 1_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
        internal const val SPARSE_IDLE_GAP_NANOS = 28_000_000L
        internal const val FAST_SPARSE_IDLE_GAP_NANOS = 20_000_000L
        internal const val FAST_IDLE_FRAME_RENDER_MAX_NANOS = 8_000_000L
        internal const val FAST_SPARSE_RENDER_MAX_NANOS = 12_000_000L
        private const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}

private const val FPS_OVERLAY_PUBLISH_INTERVAL_NANOS = 250_000_000L

// The focused window reports completed frames. Listening never requests a display tick.
internal val LocalPocketFrameMonitor = staticCompositionLocalOf<PocketFrameMonitor?> { null }

internal class PocketFrameMonitor {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var observation: WindowObservation? = null
    @Volatile
    var overlayVisible: Boolean = true
    var snapshot by mutableStateOf(FpsSnapshot())
        private set

    fun attach(window: Window) {
        if (observation?.window === window || !window.decorView.isHardwareAccelerated) return
        observation?.let { detach(it.window) }
        val next = WindowObservation(window)
        observation = next
        window.addOnFrameMetricsAvailableListener(next, frameHandler)
    }

    fun detach(window: Window) {
        val previous = observation ?: return
        if (previous.window !== window) return
        observation = null
        window.removeOnFrameMetricsAvailableListener(previous)
        snapshot = FpsSnapshot()
    }

    private inner class WindowObservation(val window: Window) : Window.OnFrameMetricsAvailableListener {
        private val windowKey = window.decorView.windowToken
        private val tracker by lazy(LazyThreadSafetyMode.NONE) { FpsWindowTracker() }
        private var lastPublishNanos = 0L
        private var lastFrameMillis = 0L
        private var lastJankLogMillis = 0L
        private var idleCheckScheduled = false
        private var lastPublishedSnapshot = FpsSnapshot()
        private val pendingSnapshot = AtomicReference<FpsSnapshot?>()
        private val publishOnMain = Runnable {
            val next = pendingSnapshot.getAndSet(null)
            if (observation === this && next != null) snapshot = next
        }

        private val idleCheck = object : Runnable {
            override fun run() {
                if (observation !== this@WindowObservation) return
                val remaining = lastFrameMillis + IDLE_MS - SystemClock.uptimeMillis()
                if (overlayVisible && remaining > 0L) {
                    frameHandler.postDelayed(this, remaining)
                    return
                }
                idleCheckScheduled = false
                lastPublishNanos = 0L
                lastFrameMillis = 0L
                tracker.reset()
                publish(FpsSnapshot())
            }
        }

        private fun publish(next: FpsSnapshot) {
            if (observation !== this || next == lastPublishedSnapshot) return
            lastPublishedSnapshot = next
            // Replace an undelivered snapshot while the main thread is busy.
            if (pendingSnapshot.getAndSet(next) == null) mainHandler.post(publishOnMain)
        }

        override fun onFrameMetricsAvailable(source: Window, metrics: FrameMetrics, dropped: Int) {
            if (observation !== this || source !== window) return
            if (!overlayVisible && !PerformanceDiagnosticsRecorder.isCaptureEnabled()) return
            val vsync = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
            val rawTotal = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (vsync <= 0L || rawTotal <= 0L) return
            val inputNs = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION).coerceAtLeast(0L)
            val animNs = metrics.getMetric(FrameMetrics.ANIMATION_DURATION).coerceAtLeast(0L)
            val measureNs = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION).coerceAtLeast(0L)
            val layoutNs = inputNs + animNs + measureNs
            val drawNs = metrics.getMetric(FrameMetrics.DRAW_DURATION).coerceAtLeast(0L)
            val syncNs = metrics.getMetric(FrameMetrics.SYNC_DURATION).coerceAtLeast(0L)
            val cmdNs = metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION).coerceAtLeast(0L)
            val swapNs = metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION).coerceAtLeast(0L)
            val cmdSwapNs = cmdNs + swapNs
            val hasApi31 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val asyncGpuNs = if (hasApi31) {
                metrics.getMetric(FrameMetrics.GPU_DURATION).coerceAtLeast(0L)
            } else -1L
            val deadlineNs = if (hasApi31) {
                metrics.getMetric(FrameMetrics.DEADLINE).coerceAtLeast(0L)
            } else 0L
            val gpuNs = if (asyncGpuNs >= 0L) maxOf(cmdSwapNs, asyncGpuNs) else cmdSwapNs
            val effectiveTotal = maxOf(rawTotal, gpuNs)

            val budgetUs = if (deadlineNs > 0L) deadlineNs / 1_000L else 16_670L
            PerformanceDiagnosticsRecorder.onFrame(
                frameMonoNs = vsync,
                budgetUs = budgetUs,
                totalUs = rawTotal / 1_000L,
                inputUs = inputNs / 1_000L,
                animationUs = animNs / 1_000L,
                layoutMeasureUs = measureNs / 1_000L,
                drawUs = drawNs / 1_000L,
                syncUs = syncNs / 1_000L,
                commandIssueUs = cmdNs / 1_000L,
                swapUs = swapNs / 1_000L,
                gpuUs = if (asyncGpuNs >= 0L) asyncGpuNs / 1_000L else -1L,
                droppedCallbacks = dropped,
                unknownDelayUs = metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION).let { if (it >= 0) it / 1_000L else -1L },
                firstDraw = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L,
                window = windowKey,
                actualVsyncNs = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
            )

            if (!overlayVisible) return

            val now = SystemClock.uptimeMillis()
            if (lastFrameMillis > 0L && now - lastFrameMillis >= IDLE_MS) tracker.reset()
            lastFrameMillis = now
            tracker.recordObservedFrame(
                frameTimeNanos = vsync,
                renderDurationNanos = rawTotal,
                layoutNanos = layoutNs,
                drawNanos = drawNs,
                syncNanos = syncNs,
                gpuNanos = gpuNs,
                deadlineNanos = deadlineNs
            )
            val missedBudget = if (deadlineNs > 0L) rawTotal > deadlineNs else effectiveTotal >= JANK_LOG_THRESHOLD_NANOS
            if (missedBudget && effectiveTotal >= JANK_LOG_THRESHOLD_NANOS && now - lastJankLogMillis >= JANK_LOG_THROTTLE_MS) {
                lastJankLogMillis = now
                val snap = tracker.latestSnapshot
                val gpuText = if (asyncGpuNs >= 0L) "${asyncGpuNs / 1_000_000L}ms" else "null"
                val deadlineText = if (deadlineNs > 0L) "${deadlineNs / 1_000_000L}ms" else "null"
                AppLogManager.log(
                    "perf_jank",
                    "fps=${snap.fps} slow=${snap.slowFramePercent}% total=${rawTotal / 1_000_000L}ms deadline=$deadlineText " +
                        "input=${inputNs / 1_000_000L}ms anim=${animNs / 1_000_000L}ms layout=${measureNs / 1_000_000L}ms " +
                        "draw=${drawNs / 1_000_000L}ms sync=${syncNs / 1_000_000L}ms cmdSwap=${cmdSwapNs / 1_000_000L}ms " +
                        "gpu=$gpuText dropped=$dropped"
                )
            }
            if (!idleCheckScheduled) {
                idleCheckScheduled = true
                frameHandler.postDelayed(idleCheck, IDLE_MS)
            }
            if (vsync - lastPublishNanos >= FPS_OVERLAY_PUBLISH_INTERVAL_NANOS) {
                val next = tracker.latestSnapshot
                if (next.sampleCount < MIN_CONTINUOUS_SAMPLES) return
                lastPublishNanos = vsync
                publish(next)
            }
        }
    }

    private companion object {
        val frameHandler by lazy {
            val worker = HandlerThread("AgentPocketFrameMetrics")
            worker.start()
            Handler(worker.looper)
        }
        const val IDLE_MS = 600L
        const val MIN_CONTINUOUS_SAMPLES = 4
        const val JANK_LOG_THRESHOLD_NANOS = 24_000_000L
        const val JANK_LOG_THROTTLE_MS = 1_500L
    }
}

@Composable
internal fun ObservePocketFrameMetrics(window: Window) {
    val monitor = LocalPocketFrameMonitor.current ?: return
    if (!LocalWindowInfo.current.isWindowFocused) return
    LifecycleResumeEffect(monitor, window) {
        monitor.attach(window)
        onPauseOrDispose { monitor.detach(window) }
    }
}

@Composable
fun FpsMonitorOverlay(
    visible: Boolean,
    night: Boolean,
    paper: Boolean,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val snapshot = LocalPocketFrameMonitor.current?.snapshot ?: return

    val paperStock = if (paper) PaperMaterialSource.resolve(night) else null
    val pillShape = RoundedCornerShape(999.dp)
    val pillBg = when {
        paperStock != null -> paperStock.card.copy(alpha = 0.92f)
        night -> Color(0xCC0D131F)
        else -> Color(0xCC121A24)
    }
    val pillBorder = when {
        paperStock != null -> paperStock.rule
        night -> Color.White.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.22f)
    }
    val textInk = paperStock?.ink ?: Color(0xFFF4F7FB)
    val dotColor = when {
        snapshot.sampleCount == 0 -> paperStock?.inkMuted ?: Color(0xFF94A3B8)
        snapshot.tier == FpsHealthTier.SMOOTH -> paperStock?.pine ?: Color(0xFF34D399)
        snapshot.tier == FpsHealthTier.WARN -> paperStock?.warn ?: Color(0xFFFBBF24)
        else -> paperStock?.vermilion ?: Color(0xFFF87171)
    }
    val stageLabel = when (snapshot.bottleneckStage) {
        FrameBottleneckStage.LAYOUT -> stringResource(R.string.fps_stage_layout)
        FrameBottleneckStage.DRAW -> stringResource(R.string.fps_stage_draw)
        FrameBottleneckStage.SYNC -> stringResource(R.string.fps_stage_sync)
        FrameBottleneckStage.GPU -> stringResource(R.string.fps_stage_gpu)
        FrameBottleneckStage.WAIT -> stringResource(R.string.fps_stage_wait)
        FrameBottleneckStage.NONE -> ""
    }
    val showStageDiag = (snapshot.slowFramePercent > 0 || snapshot.fps < FpsWindowTracker.SMOOTH_FPS_THRESHOLD) &&
        snapshot.maxFrameMs > 0 &&
        snapshot.bottleneckStage != FrameBottleneckStage.NONE
    val label = when {
        snapshot.sampleCount == 0 -> stringResource(R.string.fps_overlay_measuring)
        showStageDiag -> stringResource(
            R.string.fps_overlay_diag_fmt,
            snapshot.fps,
            snapshot.maxFrameMs,
            stageLabel,
            snapshot.bottleneckMs
        )
        snapshot.slowFramePercent > 0 -> stringResource(R.string.fps_overlay_slow_fmt, snapshot.fps, snapshot.slowFramePercent)
        else -> stringResource(R.string.fps_overlay_fmt, snapshot.fps)
    }

    Row(
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 2.dp)
            .clip(pillShape)
            .background(pillBg)
            .border(width = if (paper) 0.75.dp else 0.6.dp, color = pillBorder, shape = pillShape)
            .padding(horizontal = 6.5.dp, vertical = 1.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            color = textInk,
            fontSize = 9.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
    }
}
