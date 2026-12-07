package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID

/**
 * Schema v1 data models and pure JVM serializer for Android Performance Diagnostics
 * (`docs/designs/android-performance-diagnostics.md`, `POST /api/app/performance/reports`).
 */
internal data class PerformanceSceneSpec(
    val form: String, // "phone" | "tablet" | "foldable"
    val skin: String, // "paper_journal" | "liquid_glass"
    val renderTier: String, // "smooth_first" | "balanced" | "quality_first" | "battery_saver"
    val refreshRateHz: Int,
    val contentSizeBucket: String = "medium", // "short" | "medium" | "long"
    val paneCount: Int = 1,
    val thermalStatus: Int? = null,
    val route: String? = null,
    val overlay: String? = null,
    val windowWidthDp: Int? = null,
    val windowHeightDp: Int? = null,
)

internal data class PerformanceBuildInfo(
    val versionCode: Int,
    val versionName: String,
)

internal data class PerformanceDeviceInfo(
    val model: String,
    val manufacturer: String,
    val sdkInt: Int,
)

internal data class PerformanceActionEvent(
    val sceneId: String,
    val name: String,
    val monoNs: Long,
    val actionId: String? = null,
    val pane: String? = null,
    val source: String? = null,
    val change: String? = null,
    val appliedNs: Long? = null,
    val drawnNs: Long? = null,
    val outcome: String? = null,
    val frameStartNs: Long? = null,
    val frameTotalUs: Long? = null,
    val frameBudgetUs: Long? = null,
    val inputId: String? = null,
    val endedNs: Long? = null,
    val appliedSceneId: String? = null,
    val frameSceneId: String? = null,
)

internal data class PerformanceSpanEvent(
    val sceneId: String,
    val name: String,
    val thread: String,
    val startMonoNs: Long,
    val endMonoNs: Long,
    val threadCpuNs: Long? = null,
    val inputId: String? = null,
    val deliveryAgeMs: Long? = null,
)

internal data class PerformanceSlowFrameRecord(
    val sceneId: String,
    val monoNs: Long,
    val budgetUs: Long,
    val totalUs: Long,
    val inputUs: Long?,
    val animationUs: Long?,
    val layoutMeasureUs: Long?,
    val drawUs: Long?,
    val syncUs: Long?,
    val commandIssueUs: Long?,
    val swapUs: Long?,
    val gpuUs: Long?,
    val unknownDelayUs: Long? = null,
    val firstDraw: Boolean? = null,
)

internal data class PerformanceSceneSummaryRecord(
    val sceneId: String,
    val scene: PerformanceSceneSpec,
    val action: String?,
    val activeFrames: Int,
    val overBudgetFrames: Int,
    val exposures: Int,
    val actionCount: Int,
    val droppedCallbacks: Int,
    val maxFrameUs: Long,
    val histogram: IntArray,
)

internal object PerformanceReportHistogram {
    // Fixed 12-bucket upper boundaries in microseconds per docs/designs/android-performance-diagnostics.md:
    // [4, 8.33, 11.11, 16.67, 24, 33.33, 50, 100, 250, 500, 1000, +Inf] ms
    const val BUCKET_COUNT = 12

    private val UPPER_BOUNDS_US = longArrayOf(
        4_000L,
        8_330L,
        11_110L,
        16_670L,
        24_000L,
        33_330L,
        50_000L,
        100_000L,
        250_000L,
        500_000L,
        1_000_000L,
    )

    fun bucketIndex(durationUs: Long): Int {
        val clamped = durationUs.coerceAtLeast(0L)
        for (i in UPPER_BOUNDS_US.indices) {
            if (clamped <= UPPER_BOUNDS_US[i]) return i
        }
        return BUCKET_COUNT - 1
    }
}

internal object PerformanceReportSerializer {
    const val SCHEMA_VERSION = 1
    const val COLLECTOR_VERSION = 4
    const val MAX_PAYLOAD_BYTES = 96 * 1024
    private const val SAFE_PAYLOAD_TARGET_BYTES = 90 * 1024

    fun serialize(
        kind: String, // "incident" | "summary"
        reportId: String = UUID.randomUUID().toString(),
        recordedAtUtc: String = Instant.now().toString(),
        build: PerformanceBuildInfo,
        installId: String,
        device: PerformanceDeviceInfo,
        windowStartMonoNs: Long,
        recoveredAtMonoNs: Long?,
        sceneSummaries: List<PerformanceSceneSummaryRecord>,
        actions: List<PerformanceActionEvent>,
        spans: List<PerformanceSpanEvent>,
        slowFrames: List<PerformanceSlowFrameRecord>,
        originalFrameCount: Int,
        actionScenes: Map<String, PerformanceSceneSpec> = emptyMap(),
    ): String {
        val uniqueScenes = LinkedHashMap<String, PerformanceSceneSpec>()
        for (summary in sceneSummaries) {
            uniqueScenes.putIfAbsent(summary.sceneId, summary.scene)
        }
        uniqueScenes.putAll(actionScenes)
        val validSceneIds = uniqueScenes.keys

        val filteredActions = actions.filter { it.sceneId in validSceneIds && it.name.isNotBlank() }
        val filteredSpans = spans.filter { it.sceneId in validSceneIds && it.name.isNotBlank() }
        val filteredSlow = if (kind == "summary") {
            emptyList()
        } else {
            slowFrames.filter { it.sceneId in validSceneIds }
        }

        var keptActions = filteredActions
        var keptSpans = filteredSpans

        fun buildJson(keptSlow: List<PerformanceSlowFrameRecord>, truncatedReason: String?): String {
            val root = JSONObject()
            root.put("schemaVersion", SCHEMA_VERSION)
            root.put("kind", kind)
            root.put("reportId", reportId)
            root.put("recordedAtUtc", recordedAtUtc)
            root.put(
                "build",
                JSONObject()
                    .put("versionCode", build.versionCode.coerceAtLeast(0))
                    .put("versionName", build.versionName.ifBlank { "unknown" })
            )
            root.put("installId", installId.ifBlank { "unknown-install" })
            root.put(
                "device",
                JSONObject()
                    .put("model", device.model.ifBlank { "unknown" })
                    .put("manufacturer", device.manufacturer.ifBlank { "unknown" })
                    .put("sdkInt", device.sdkInt.coerceAtLeast(1))
            )
            root.put("collectorVersion", COLLECTOR_VERSION)

            val scenesArr = JSONArray()
            for ((sid, sc) in uniqueScenes) {
                scenesArr.put(
                    JSONObject()
                        .put("sceneId", sid)
                        .put("form", sc.form)
                        .put("skin", sc.skin)
                        .put("renderTier", sc.renderTier)
                        .put("refreshRateHz", sc.refreshRateHz.coerceAtLeast(1))
                        .put("contentSizeBucket", sc.contentSizeBucket)
                        .put("paneCount", sc.paneCount.coerceAtLeast(1))
                        .apply {
                            sc.route?.let { put("route", it) }
                            sc.overlay?.let { put("overlay", it) }
                            sc.windowWidthDp?.let { put("windowWidthDp", it) }
                            sc.windowHeightDp?.let { put("windowHeightDp", it) }
                        }
                        .put("thermalStatus", sc.thermalStatus ?: JSONObject.NULL)
                )
            }
            root.put("scenes", scenesArr)

            val actionsArr = JSONArray()
            for (act in keptActions) {
                actionsArr.put(
                    JSONObject()
                        .put("sceneId", act.sceneId)
                        .put("name", act.name)
                        .put("offsetUs", ((act.monoNs - windowStartMonoNs) / 1_000L).coerceAtLeast(0L))
                        .apply {
                            act.actionId?.let { put("actionId", it) }
                            act.pane?.let { put("pane", it) }
                            act.source?.let { put("source", it) }
                            act.change?.let { put("change", it) }
                            act.outcome?.let { put("outcome", it) }
                            act.inputId?.let { put("inputId", it) }
                            act.appliedSceneId?.let { put("appliedSceneId", it) }
                            act.frameSceneId?.let { put("frameSceneId", it) }
                            act.endedNs?.let { put("endAfterUs", (it - act.monoNs).coerceAtLeast(0L) / 1000L) }
                            act.frameStartNs?.let { stamp ->
                                put("frameMatch", "window_vsync")
                                put("frameStartOffsetUs", (stamp - windowStartMonoNs) / 1000L)
                                put("frameTotalUs", act.frameTotalUs)
                                put("frameBudgetUs", act.frameBudgetUs)
                            }
                            act.appliedNs?.let { put("applyAfterUs", (it - act.monoNs).coerceAtLeast(0L) / 1000L) }
                            act.drawnNs?.let { put("drawAfterUs", (it - act.monoNs).coerceAtLeast(0L) / 1000L) }
                        }
                )
            }
            root.put("actions", actionsArr)

            val spansArr = JSONArray()
            for (sp in keptSpans) {
                val startUs = ((sp.startMonoNs - windowStartMonoNs) / 1_000L).coerceAtLeast(0L)
                val endUs = ((sp.endMonoNs - windowStartMonoNs) / 1_000L).coerceAtLeast(startUs)
                spansArr.put(
                    JSONObject()
                        .put("sceneId", sp.sceneId)
                        .put("name", sp.name)
                        .put("thread", sp.thread.ifBlank { "main" })
                        .put("startUs", startUs)
                        .put("endUs", endUs)
                        .put("inputId", sp.inputId)
                        .put("deliveryAgeMs", sp.deliveryAgeMs)
                        .apply {
                            // A clipped span has no matching CPU interval.
                            if (sp.startMonoNs >= windowStartMonoNs) {
                                sp.threadCpuNs?.takeIf { it in 0..(sp.endMonoNs - sp.startMonoNs) }
                                    ?.let { put("threadCpuUs", it / 1_000L) }
                            }
                        }
                )
            }
            root.put("spans", spansArr)

            val bySceneArr = JSONArray()
            for (sum in sceneSummaries) {
                val hist = IntArray(PerformanceReportHistogram.BUCKET_COUNT)
                for (i in hist.indices) {
                    hist[i] = if (i < sum.histogram.size) sum.histogram[i].coerceAtLeast(0) else 0
                }
                val histSum = hist.sum()
                val effectiveActive = histSum
                val effectiveOver = sum.overBudgetFrames.coerceIn(0, effectiveActive)
                val histArr = JSONArray()
                for (b in hist) histArr.put(b)
                bySceneArr.put(
                    JSONObject()
                        .put("sceneId", sum.sceneId)
                        .put("action", sum.action?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                        .put("activeFrames", effectiveActive)
                        .put("overBudgetFrames", effectiveOver)
                        .put("exposures", sum.exposures.coerceAtLeast(1))
                        .put("actionCount", sum.actionCount.coerceAtLeast(0))
                        .put("droppedCallbacks", sum.droppedCallbacks.coerceAtLeast(0))
                        .put("maxFrameUs", sum.maxFrameUs.coerceAtLeast(0L))
                        .put("histogram", histArr)
                )
            }
            root.put("frameSummary", JSONObject().put("byScene", bySceneArr))

            val slowArr = JSONArray()
            for (sf in keptSlow) {
                slowArr.put(
                    JSONObject()
                        .put("sceneId", sf.sceneId)
                        .put("offsetUs", ((sf.monoNs - windowStartMonoNs) / 1_000L).coerceAtLeast(0L))
                        .put("budgetUs", sf.budgetUs.coerceAtLeast(1L))
                        .put("totalUs", sf.totalUs.coerceAtLeast(0L))
                        .put("inputUs", sf.inputUs ?: JSONObject.NULL)
                        .put("animationUs", sf.animationUs ?: JSONObject.NULL)
                        .put("layoutMeasureUs", sf.layoutMeasureUs ?: JSONObject.NULL)
                        .put("drawUs", sf.drawUs ?: JSONObject.NULL)
                        .put("syncUs", sf.syncUs ?: JSONObject.NULL)
                        .put("commandIssueUs", sf.commandIssueUs ?: JSONObject.NULL)
                        .put("swapUs", sf.swapUs ?: JSONObject.NULL)
                        .put("gpuUs", sf.gpuUs ?: JSONObject.NULL)
                        .put("unknownDelayUs", sf.unknownDelayUs ?: JSONObject.NULL)
                        .put("firstDraw", sf.firstDraw ?: JSONObject.NULL)
                )
            }
            root.put("slowFrames", slowArr)

            val comp = JSONObject()
                .put("originalFrames", originalFrameCount.coerceAtLeast(0))
                .put("retainedFrames", keptSlow.size)
                .put("observedSlowFrames", filteredSlow.size)
                .put("omittedSlowFrames", filteredSlow.size - keptSlow.size)
            if (recoveredAtMonoNs != null) {
                comp.put("recoveredAtUs", ((recoveredAtMonoNs - windowStartMonoNs) / 1_000L).coerceAtLeast(0L))
            }
            if (truncatedReason != null) {
                comp.put("truncatedReason", truncatedReason)
                comp.put("omittedActions", filteredActions.size - keptActions.size)
                comp.put("omittedSpans", filteredSpans.size - keptSpans.size)
            }
            root.put("completeness", comp)
            return root.toString()
        }

        var candidate = buildJson(filteredSlow, null)
        if (candidate.toByteArray(StandardCharsets.UTF_8).size <= MAX_PAYLOAD_BYTES) {
            return candidate
        }
        // A busy cross-pane timeline can fill the packet even with one slow frame.
        // Leave room for the trigger and keep recent actions and spans when trimming.
        val worst = filteredSlow.maxByOrNull { it.totalUs }?.let(::listOf).orEmpty()
        while (buildJson(worst, "payload_budget").toByteArray(StandardCharsets.UTF_8).size > SAFE_PAYLOAD_TARGET_BYTES) {
            when {
                keptSpans.isNotEmpty() -> keptSpans = keptSpans.takeLast(keptSpans.size / 2)
                keptActions.isNotEmpty() -> keptActions = keptActions.takeLast(keptActions.size / 2)
                else -> break
            }
        }
        // Keep the worst slow frames first within the 96 KiB wire budget.
        var limit = (filteredSlow.size / 2).coerceAtLeast(1)
        val sortedBySeverity = filteredSlow.sortedByDescending { it.totalUs }
        while (limit > 0) {
            val subset = sortedBySeverity.take(limit).sortedBy { it.monoNs }
            candidate = buildJson(subset, "payload_budget")
            if (candidate.toByteArray(StandardCharsets.UTF_8).size <= SAFE_PAYLOAD_TARGET_BYTES) {
                return candidate
            }
            limit = if (limit == 1) 0 else limit / 2
        }
        return buildJson(emptyList(), "payload_budget")
    }
}
