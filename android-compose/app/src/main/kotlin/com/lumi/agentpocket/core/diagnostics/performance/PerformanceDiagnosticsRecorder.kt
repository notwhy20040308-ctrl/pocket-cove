package com.lumi.agentpocket

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Single process-level on-demand performance diagnostics collector (`docs/designs/android-performance-diagnostics.md`).
 *
 * - Strictly opt-in/toggleable (`captureEnabledFlow`): when OFF, [onFrame] returns immediately with zero work.
 * - Shares the single [PocketFrameMonitor] listener (never installs a second FrameMetrics callback).
 * - Stores frame samples in pre-allocated primitive ring buffers (8192 frames, 30s window) with zero per-frame allocations.
 * - Emits both `incident` reports (frame > 100ms or >= 5 over-budget frames in 1s) and normal-scene `summary` reports
 *   (every 60s or on scene change) into [PerformanceReportQueue] off the main thread.
 */
internal object PerformanceDiagnosticsRecorder {
    private const val PREFS_NAME = "agent_pocket_perf_diag"
    private const val KEY_CAPTURE_ENABLED = "perf_capture_enabled"
    private const val KEY_AUTO_UPLOAD = "perf_auto_upload_enabled"
    private const val KEY_INSTALL_ID = "perf_install_id"

    private const val RING_CAPACITY = 8192
    private const val INCIDENT_WINDOW_NS = 13_000_000_000L // ~10s pre + 3s post
    private const val SEVERE_FRAME_US = 100_000L // >100ms triggers immediately
    private const val BURST_OVER_BUDGET_COUNT = 5
    private const val BURST_WINDOW_NS = 1_000_000_000L
    private const val INCIDENT_COOLDOWN_NS = 12_000_000_000L
    private const val SUMMARY_FLUSH_INTERVAL_NS = 60_000_000_000L
    private const val MAX_ACTIONS_RING = 256
    private const val MAX_SPANS_RING = 256

    private val _captureEnabled = MutableStateFlow(false)
    val captureEnabledFlow: StateFlow<Boolean> = _captureEnabled.asStateFlow()

    private val _autoUploadEnabled = MutableStateFlow(true)
    val autoUploadEnabledFlow: StateFlow<Boolean> = _autoUploadEnabled.asStateFlow()

    @Volatile
    private var captureEnabled = false

    @Volatile
    private var autoUploadEnabled = true

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var installId: String = ""

    @Volatile
    private var buildInfo = PerformanceBuildInfo(0, "unknown")

    @Volatile
    private var deviceInfo = PerformanceDeviceInfo("unknown", "unknown", 0)

    @Volatile
    private var onReportQueuedCallback: (() -> Unit)? = null

    private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AgentPocketPerfWriter").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    private val lock = Any()

    // Owned by the FrameMetrics handler. Each sample references the existing scene registration.
    private val monoNs = LongArray(RING_CAPACITY)
    private val scenes = arrayOfNulls<Pair<String, PerformanceSceneSpec>>(RING_CAPACITY)
    private val budgetUsArr = LongArray(RING_CAPACITY)
    private val totalUsArr = LongArray(RING_CAPACITY)
    private val inputUsArr = LongArray(RING_CAPACITY)
    private val animUsArr = LongArray(RING_CAPACITY)
    private val layoutUsArr = LongArray(RING_CAPACITY)
    private val drawUsArr = LongArray(RING_CAPACITY)
    private val syncUsArr = LongArray(RING_CAPACITY)
    private val cmdUsArr = LongArray(RING_CAPACITY)
    private val swapUsArr = LongArray(RING_CAPACITY)
    private val delayUsArr = LongArray(RING_CAPACITY)
    private val firstDrawArr = BooleanArray(RING_CAPACITY)
    private val gpuUsArr = LongArray(RING_CAPACITY)
    private val overBudgetArr = BooleanArray(RING_CAPACITY)
    private var ringHead = 0
    private var ringCount = 0

    // Active scene registry (id -> spec)
    private val sceneList = ArrayList<Pair<String, PerformanceSceneSpec>>()
    private var currentSceneIndex = -1
    @Volatile private var currentSceneId = ""
    private var currentActionName: String? = null
    private var currentActionSetMonoNs = 0L

    // Rolling summary accumulators for normal-scene denominator reports
    private class SceneAccumulator(val sceneId: String, val scene: PerformanceSceneSpec) {
        var lastAction: String? = null
        var activeFrames = 0
        var overBudgetFrames = 0
        var exposures = 1
        var actionCount = 0
        var droppedCallbacks = 0
        var maxFrameUs = 0L
        val histogram = IntArray(PerformanceReportHistogram.BUCKET_COUNT)
        var firstMonoNs = 0L
    }

    private var summaryAccumulators = LinkedHashMap<String, SceneAccumulator>()
    private var summaryHasFrames = false
    private var lastSummaryFlushMonoNs = 0L
    private var lastIncidentEmitMonoNs = 0L
    private val recentOverBudgetMonoNs = LongArray(BURST_OVER_BUDGET_COUNT)
    private var recentOverBudgetIdx = 0
    private var recentOverBudgetCount = 0

    private val actionRing = LinkedHashMap<String, PerformanceActionEvent>(MAX_ACTIONS_RING)
    private val spanRing = ArrayDeque<PerformanceSpanEvent>(MAX_SPANS_RING)

    fun initialize(context: Context, versionName: String, versionCode: Long) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        buildInfo = PerformanceBuildInfo(versionCode.toInt().coerceAtLeast(0), versionName.ifBlank { "unknown" })
        deviceInfo = PerformanceDeviceInfo(
            model = Build.MODEL.orEmpty().ifBlank { "unknown" },
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "unknown" },
            sdkInt = Build.VERSION.SDK_INT,
        )
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedCapture = prefs.getBoolean(KEY_CAPTURE_ENABLED, false)
        val storedAuto = prefs.getBoolean(KEY_AUTO_UPLOAD, true)
        var storedInstall = prefs.getString(KEY_INSTALL_ID, "").orEmpty().trim()
        if (storedInstall.isEmpty()) {
            storedInstall = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_INSTALL_ID, storedInstall).apply()
        }
        installId = storedInstall
        captureEnabled = storedCapture
        autoUploadEnabled = storedAuto
        _captureEnabled.value = storedCapture
        _autoUploadEnabled.value = storedAuto
        writerExecutor.execute { PerformanceReportQueue.refreshStats(appCtx) }
    }

    fun setOnReportQueued(callback: (() -> Unit)?) {
        onReportQueuedCallback = callback
    }

    fun isCaptureEnabled(): Boolean = captureEnabled

    fun setCaptureEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        captureEnabled = enabled
        _captureEnabled.value = enabled
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CAPTURE_ENABLED, enabled)
            .apply()
        if (!enabled) {
            flushSummaryNow(System.nanoTime())
        }
        AppLogManager.log("perf_diag", "capture_enabled=$enabled")
    }

    fun setAutoUploadEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        autoUploadEnabled = enabled
        _autoUploadEnabled.value = enabled
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_UPLOAD, enabled)
            .apply()
        AppLogManager.log("perf_diag", "auto_upload=$enabled")
    }

    fun updateScene(spec: PerformanceSceneSpec, nowMonoNs: Long = System.nanoTime()) {
        synchronized(lock) {
            if (currentSceneIndex >= 0 && sceneList[currentSceneIndex].second == spec) {
                return
            }
            val existingIdx = sceneList.indexOfFirst { it.second == spec }
            if (existingIdx >= 0) {
                currentSceneIndex = existingIdx
                currentSceneId = sceneList[existingIdx].first
                summaryAccumulators[currentSceneId]?.let { it.exposures++ }
            } else {
                val nextId = "s${sceneList.size + 1}"
                sceneList.add(nextId to spec)
                currentSceneIndex = sceneList.lastIndex
                currentSceneId = nextId
            }
            if (captureEnabled && lastSummaryFlushMonoNs > 0L && nowMonoNs - lastSummaryFlushMonoNs >= 15_000_000_000L) {
                flushSummaryLocked(nowMonoNs)
            }
        }
    }

    fun recordAction(name: String, nowMonoNs: Long = System.nanoTime()) {
        beginAction(name, null, null, nowMonoNs)
    }

    private val actionEpoch by lazy { UUID.randomUUID().toString().take(12) }
    private var nextAction = 0L

    fun beginAction(name: String, pane: String?, source: String?, now: Long = System.nanoTime()): String? {
        if (!captureEnabled || name.isBlank()) return null
        synchronized(lock) {
            if (!captureEnabled || currentSceneId.isBlank()) return null
            val sid = currentSceneId
            val id = "$actionEpoch-${++nextAction}"
            if (source != "system" && source != "input") {
                currentActionName = name
                currentActionSetMonoNs = now
            }
            if (actionRing.size >= MAX_ACTIONS_RING) actionRing.remove(actionRing.keys.first())
            actionRing[id] = PerformanceActionEvent(
                sid, name, now, id, pane, source, outcome = "observed",
                inputId = if (source == "user") PerformanceInputDispatch.currentId() else null,
            )
            val acc = summaryAccumulators.getOrPut(sid) {
                SceneAccumulator(sid, sceneList[currentSceneIndex].second).also { it.firstMonoNs = now }
            }
            if (source != "system" && source != "input") {
                acc.lastAction = name
                acc.actionCount++
            }
            return id
        }
    }

    private val pendingDraws = PerformanceDrawMatcher(MAX_ACTIONS_RING)

    fun drawnInWindow(id: String, window: android.os.IBinder?, drawingMs: Long) = synchronized(lock) {
        actionRing[id]?.let {
            actionRing[id] = it.copy(drawnNs = System.nanoTime(), outcome = "drawn")
            if (window != null && drawingMs > 0) pendingDraws.add(id, window, drawingMs)
        }
        Unit
    }

    fun applied(id: String, change: String) = synchronized(lock) {
        actionRing[id]?.let { actionRing[id] = it.copy(change = change, appliedNs = System.nanoTime(), appliedSceneId = currentSceneId, outcome = "applied") }
        Unit
    }

    fun finish(id: String, outcome: String) = synchronized(lock) {
        actionRing[id]?.let {
            val now = System.nanoTime()
            actionRing[id] = it.copy(drawnNs = if (outcome == "drawn") now else null, outcome = outcome, endedNs = now)
        }
        Unit
    }

    /** Synchronous work only. Both CPU clock reads run on the calling thread. */
    inline fun <T> measureWork(
        name: String,
        inputId: String? = null,
        deliveryAgeMs: Long? = null,
        work: () -> T,
    ): T {
        if (!captureEnabled) return work()
        val scene = currentSceneId
        if (scene.isEmpty()) return work()
        val start = System.nanoTime()
        val startCpu = android.os.Debug.threadCpuTimeNanos()
        try {
            return work()
        } finally {
            val endCpu = android.os.Debug.threadCpuTimeNanos()
            val end = System.nanoTime()
            if (end - start >= 1_000_000L || (deliveryAgeMs ?: 0L) >= 16L) {
                val cpu = if (startCpu > 0 && endCpu >= startCpu) endCpu - startCpu else null
                val thread = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) "main" else "worker"
                synchronized(lock) {
                    if (captureEnabled) {
                        if (spanRing.size >= MAX_SPANS_RING) spanRing.removeFirst()
                        spanRing.addLast(PerformanceSpanEvent(scene, name, thread, start, end, cpu, inputId, deliveryAgeMs))
                    }
                }
            }
        }
    }

    /**
     * Zero-allocation hot path called from the single FrameMetrics handler thread.
     * Pass `-1L` for unavailable stage metrics (serialized as `null`).
     */
    fun onFrame(
        frameMonoNs: Long,
        budgetUs: Long,
        totalUs: Long,
        inputUs: Long,
        animationUs: Long,
        layoutMeasureUs: Long,
        drawUs: Long,
        syncUs: Long,
        commandIssueUs: Long,
        swapUs: Long,
        gpuUs: Long,
        droppedCallbacks: Int,
        unknownDelayUs: Long,
        firstDraw: Boolean,
        window: android.os.IBinder?,
        actualVsyncNs: Long,
    ) {
        if (!captureEnabled) return
        val effectiveBudget = budgetUs.coerceAtLeast(1_000L)
        val overBudget = totalUs > effectiveBudget
        var incidentActions: List<PerformanceActionEvent>? = null
        var incidentSpans: List<PerformanceSpanEvent> = emptyList()

        synchronized(lock) {
            if (!captureEnabled) return
            if (currentSceneIndex < 0) return
            if (pendingDraws.hasPending) pendingDraws.match(window, actualVsyncNs) { id ->
                actionRing[id]?.let {
                    actionRing[id] = it.copy(frameStartNs = frameMonoNs, frameTotalUs = totalUs,
                        frameBudgetUs = effectiveBudget, frameSceneId = currentSceneId)
                }
            }
            val sIdx = currentSceneIndex
            val sid = currentSceneId
            val tail = (ringHead + ringCount) % RING_CAPACITY
            if (ringCount == RING_CAPACITY) {
                ringHead = (ringHead + 1) % RING_CAPACITY
            } else {
                ringCount++
            }
            monoNs[tail] = frameMonoNs
            scenes[tail] = sceneList[sIdx]
            budgetUsArr[tail] = effectiveBudget
            totalUsArr[tail] = totalUs
            inputUsArr[tail] = inputUs
            animUsArr[tail] = animationUs
            layoutUsArr[tail] = layoutMeasureUs
            drawUsArr[tail] = drawUs
            syncUsArr[tail] = syncUs
            cmdUsArr[tail] = commandIssueUs
            swapUsArr[tail] = swapUs
            delayUsArr[tail] = unknownDelayUs
            firstDrawArr[tail] = firstDraw
            gpuUsArr[tail] = gpuUs
            overBudgetArr[tail] = overBudget

            val acc = summaryAccumulators.getOrPut(sid) {
                SceneAccumulator(sid, sceneList[sIdx].second).also { it.firstMonoNs = frameMonoNs }
            }
            if (acc.firstMonoNs == 0L) acc.firstMonoNs = frameMonoNs
            acc.activeFrames++
            summaryHasFrames = true
            if (overBudget) acc.overBudgetFrames++
            if (droppedCallbacks > 0) acc.droppedCallbacks += droppedCallbacks
            if (totalUs > acc.maxFrameUs) acc.maxFrameUs = totalUs
            acc.histogram[PerformanceReportHistogram.bucketIndex(totalUs)]++
            if (currentActionName != null && frameMonoNs - currentActionSetMonoNs <= 3_000_000_000L) {
                acc.lastAction = currentActionName
            }

            if (lastSummaryFlushMonoNs == 0L) lastSummaryFlushMonoNs = frameMonoNs

            if (overBudget) {
                recentOverBudgetMonoNs[recentOverBudgetIdx] = frameMonoNs
                recentOverBudgetIdx = (recentOverBudgetIdx + 1) % BURST_OVER_BUDGET_COUNT
                if (recentOverBudgetCount < BURST_OVER_BUDGET_COUNT) recentOverBudgetCount++

                val burstTriggered = recentOverBudgetCount >= BURST_OVER_BUDGET_COUNT &&
                    (frameMonoNs - oldestBurstTimestampLocked()) <= BURST_WINDOW_NS
                val severeTriggered = totalUs > SEVERE_FRAME_US
                if ((severeTriggered || burstTriggered) &&
                    (lastIncidentEmitMonoNs == 0L || frameMonoNs - lastIncidentEmitMonoNs >= INCIDENT_COOLDOWN_NS)
                ) {
                    lastIncidentEmitMonoNs = frameMonoNs
                    incidentActions = actionRing.values.toList()
                    incidentSpans = spanRing.toList()
                }
            }

            if (frameMonoNs - lastSummaryFlushMonoNs >= SUMMARY_FLUSH_INTERVAL_NS) {
                flushSummaryLocked(frameMonoNs)
            }
        }
        incidentActions?.let { captureIncident(frameMonoNs, it, incidentSpans) }
    }

    fun flushSummaryNow(nowMonoNs: Long = System.nanoTime()) {
        synchronized(lock) {
            flushSummaryLocked(nowMonoNs)
        }
    }

    private fun oldestBurstTimestampLocked(): Long {
        var minTs = Long.MAX_VALUE
        for (i in 0 until recentOverBudgetCount) {
            val v = recentOverBudgetMonoNs[i]
            if (v < minTs) minTs = v
        }
        return minTs
    }

    private fun captureIncident(
        triggerMonoNs: Long,
        actions: List<PerformanceActionEvent>,
        spans: List<PerformanceSpanEvent>,
    ) {
        val ctx = appContextRef ?: return
        val cutoff = triggerMonoNs - INCIDENT_WINDOW_NS
        val localScenes = LinkedHashMap<String, SceneAccumulator>()
        val slowList = ArrayList<PerformanceSlowFrameRecord>()
        var windowStart = triggerMonoNs
        var originalFrames = 0

        for (i in 0 until ringCount) {
            val idx = (ringHead + i) % RING_CAPACITY
            val ts = monoNs[idx]
            if (ts < cutoff) continue
            if (ts < windowStart) windowStart = ts
            originalFrames++
            val (sid, spec) = checkNotNull(scenes[idx])
            val acc = localScenes.getOrPut(sid) { SceneAccumulator(sid, spec).also { it.firstMonoNs = ts } }
            val total = totalUsArr[idx]
            val over = overBudgetArr[idx]
            acc.activeFrames++
            if (over) acc.overBudgetFrames++
            if (total > acc.maxFrameUs) acc.maxFrameUs = total
            acc.histogram[PerformanceReportHistogram.bucketIndex(total)]++
            if (over) {
                slowList.add(
                    PerformanceSlowFrameRecord(
                        sceneId = sid,
                        monoNs = ts,
                        budgetUs = budgetUsArr[idx],
                        totalUs = total,
                        inputUs = inputUsArr[idx].takeIf { it >= 0L },
                        animationUs = animUsArr[idx].takeIf { it >= 0L },
                        layoutMeasureUs = layoutUsArr[idx].takeIf { it >= 0L },
                        drawUs = drawUsArr[idx].takeIf { it >= 0L },
                        syncUs = syncUsArr[idx].takeIf { it >= 0L },
                        commandIssueUs = cmdUsArr[idx].takeIf { it >= 0L },
                        swapUs = swapUsArr[idx].takeIf { it >= 0L },
                        gpuUs = gpuUsArr[idx].takeIf { it >= 0L },
                        unknownDelayUs = delayUsArr[idx].takeIf { it >= 0L },
                        firstDraw = firstDrawArr[idx],
                    )
                )
            }
        }
        if (localScenes.isEmpty()) return
        val acts = actions.filter { (it.endedNs ?: it.drawnNs ?: it.appliedNs ?: it.monoNs) >= cutoff }
        val actionScenes = synchronized(lock) { scenesFor(acts) }
        acts.minOfOrNull { it.monoNs }?.let { windowStart = minOf(windowStart, it) }
        for (a in acts) {
            if (a.source == "system" || a.source == "input") continue
            localScenes[a.sceneId]?.let {
                it.lastAction = a.name
                it.actionCount++
            }
        }
        val spns = spans.filter { it.endMonoNs >= cutoff && it.sceneId in localScenes }
        val summaries = localScenes.values.map { acc ->
            PerformanceSceneSummaryRecord(
                sceneId = acc.sceneId,
                scene = acc.scene,
                action = acc.lastAction,
                activeFrames = acc.activeFrames,
                overBudgetFrames = acc.overBudgetFrames,
                exposures = acc.exposures,
                actionCount = acc.actionCount,
                droppedCallbacks = acc.droppedCallbacks,
                maxFrameUs = acc.maxFrameUs,
                histogram = acc.histogram.copyOf(),
            )
        }
        val snapBuild = buildInfo
        val snapDevice = deviceInfo
        val snapInstall = installId
        writerExecutor.execute {
            val reportId = UUID.randomUUID().toString()
            val recordedAt = Instant.now().toString()
            val json = PerformanceReportSerializer.serialize(
                kind = "incident",
                reportId = reportId,
                recordedAtUtc = recordedAt,
                build = snapBuild,
                installId = snapInstall,
                device = snapDevice,
                windowStartMonoNs = windowStart,
                recoveredAtMonoNs = triggerMonoNs,
                sceneSummaries = summaries,
                actions = acts,
                spans = spns,
                slowFrames = slowList,
                originalFrameCount = originalFrames,
                actionScenes = actionScenes,
            )
            PerformanceReportQueue.enqueueAtomic(ctx, reportId, json)
            if (autoUploadEnabled) onReportQueuedCallback?.invoke()
        }
    }

    private fun scenesFor(actions: List<PerformanceActionEvent>): Map<String, PerformanceSceneSpec> {
        val ids = buildSet {
            for (event in actions) {
                add(event.sceneId)
                event.appliedSceneId?.let { add(it) }
                event.frameSceneId?.let { add(it) }
            }
        }
        return sceneList.filter { it.first in ids }.toMap()
    }

    private fun flushSummaryLocked(nowMonoNs: Long) {
        val ctx = appContextRef ?: return
        val previousFlush = lastSummaryFlushMonoNs
        lastSummaryFlushMonoNs = nowMonoNs
        if (!summaryHasFrames) return
        val selectedActions = actionRing.values.filter {
            (it.endedNs ?: it.drawnNs ?: it.appliedNs ?: it.monoNs) >= previousFlush
        }.takeLast(48)
        val actionScenes = scenesFor(selectedActions)
        val pending = summaryAccumulators
        summaryAccumulators = LinkedHashMap()
        summaryHasFrames = false
        val snapBuild = buildInfo
        val snapDevice = deviceInfo
        val snapInstall = installId
        writerExecutor.execute {
            var windowStart = selectedActions.minOfOrNull { it.monoNs } ?: nowMonoNs
            var totalFrames = 0
            val summaries = pending.values.filter { it.activeFrames > 0 }.map { acc ->
                if (acc.firstMonoNs in 1 until windowStart) windowStart = acc.firstMonoNs
                totalFrames += acc.activeFrames
                PerformanceSceneSummaryRecord(
                    sceneId = acc.sceneId,
                    scene = acc.scene,
                    action = acc.lastAction,
                    activeFrames = acc.activeFrames,
                    overBudgetFrames = acc.overBudgetFrames,
                    exposures = acc.exposures,
                    actionCount = acc.actionCount,
                    droppedCallbacks = acc.droppedCallbacks,
                    maxFrameUs = acc.maxFrameUs,
                    histogram = acc.histogram,
                )
            }
            val reportId = UUID.randomUUID().toString()
            val recordedAt = Instant.now().toString()
            val json = PerformanceReportSerializer.serialize(
                kind = "summary",
                reportId = reportId,
                recordedAtUtc = recordedAt,
                build = snapBuild,
                installId = snapInstall,
                device = snapDevice,
                windowStartMonoNs = windowStart,
                recoveredAtMonoNs = null,
                sceneSummaries = summaries,
                actions = selectedActions,
                spans = emptyList(),
                slowFrames = emptyList(),
                originalFrameCount = totalFrames,
                actionScenes = actionScenes,
            )
            PerformanceReportQueue.enqueueAtomic(ctx, reportId, json)
            if (autoUploadEnabled) onReportQueuedCallback?.invoke()
        }
    }
}
