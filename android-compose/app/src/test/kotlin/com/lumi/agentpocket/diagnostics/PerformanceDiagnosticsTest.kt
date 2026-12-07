package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class PerformanceDiagnosticsTest {

    @Test
    fun frameReceiptRequiresSameWindowAndActualVsyncAndMayMatchTwoViewsExactlyOnce() {
        val matcher = PerformanceDrawMatcher(5)
        val activity = Any()
        val dialog = Any()
        val seen = mutableListOf<String>()
        matcher.add("tap", activity, 240)
        matcher.add("append", activity, 240)
        matcher.add("open", dialog, 240)
        matcher.match(activity, 239_000_000L) { seen.add(it) }
        assertTrue(seen.isEmpty())
        matcher.match(activity, 240_998_000L) { seen.add(it) }
        matcher.match(activity, 240_998_000L) { seen.add(it) }
        assertEquals(setOf("tap", "append"), seen.toSet())
        assertEquals(2, seen.size)
        matcher.match(dialog, 240_900_000L) { seen.add(it) }
        assertEquals("open", seen.last())
    }

    @Test
    fun onlyTheAcceptedTargetCanCompleteAnActionAndSupersededInputKeepsItsOutcome() {
        val events = mutableListOf<String>()
        val probe = PerformanceScreenProbe("secondary",
            start = { name, pane, source -> events.add("$name:$pane:$source"); name },
            apply = { id, change -> events.add("$id:$change") },
            end = { id, outcome -> events.add("$id:$outcome") },
        )
        probe.begin("first", 1)
        probe.begin("second", 2)
        assertFalse(probe.applied(1, "stale"))
        probe.drawn()
        assertTrue(probe.applied(2, "visible"))
        assertFalse(probe.applied(2, "duplicate"))
        probe.drawn()
        probe.drawn()
        probe.begin("append", 3, source = "system")
        probe.cancel()
        assertEquals(listOf("first:secondary:user", "first:superseded", "second:secondary:user",
            "second:visible", "second:drawn", "append:secondary:system", "append:detached"), events)
    }

    @Test
    fun contentBucketDistinguishesShortChatsFromOneLongReplyAndLongHistories() {
        val turn = PocketModels.TurnNode().apply { fullText = "Hello" }
        assertEquals("short", performanceContentBucket(listOf(turn)))
        assertEquals("medium", performanceContentBucket(List(8) { turn }))
        assertEquals("long", performanceContentBucket(List(32) { turn }))
        turn.fullText = "a".repeat(8192)
        assertEquals("long", performanceContentBucket(listOf(turn)))
    }

    @Test
    fun histogramBucketsCoverAllTwelveBoundariesAndSumMatchesActiveFrames() {
        assertEquals(0, PerformanceReportHistogram.bucketIndex(3_500L))
        assertEquals(1, PerformanceReportHistogram.bucketIndex(8_330L))
        assertEquals(2, PerformanceReportHistogram.bucketIndex(11_000L))
        assertEquals(3, PerformanceReportHistogram.bucketIndex(16_670L))
        assertEquals(4, PerformanceReportHistogram.bucketIndex(23_000L))
        assertEquals(5, PerformanceReportHistogram.bucketIndex(33_000L))
        assertEquals(6, PerformanceReportHistogram.bucketIndex(49_000L))
        assertEquals(7, PerformanceReportHistogram.bucketIndex(54_000L))
        assertEquals(8, PerformanceReportHistogram.bucketIndex(200_000L))
        assertEquals(9, PerformanceReportHistogram.bucketIndex(400_000L))
        assertEquals(10, PerformanceReportHistogram.bucketIndex(900_000L))
        assertEquals(11, PerformanceReportHistogram.bucketIndex(1_500_000L))
    }

    @Test
    fun serializerMatchesGatewayV1SchemaAndTestVectorWithNullGpu() {
        val hist = IntArray(PerformanceReportHistogram.BUCKET_COUNT)
        hist[1] = 99
        hist[7] = 1
        val scene = PerformanceSceneSpec(
            form = "tablet",
            skin = "paper_journal",
            renderTier = "balanced",
            refreshRateHz = 120,
            contentSizeBucket = "long",
            paneCount = 1,
            thermalStatus = null,
        )
        val raw = PerformanceReportSerializer.serialize(
            kind = "incident",
            reportId = "97c4a4b7-01e3-48ed-81cc-9a9dc204e7c1",
            recordedAtUtc = "2026-12-05T10:00:00Z",
            build = PerformanceBuildInfo(versionCode = 311, versionName = "1.0.292"),
            installId = "fixture-install",
            device = PerformanceDeviceInfo(model = "Xiaomi Pad", manufacturer = "Xiaomi", sdkInt = 35),
            windowStartMonoNs = 1_000_000_000L,
            recoveredAtMonoNs = 1_063_000_000L,
            sceneSummaries = listOf(
                PerformanceSceneSummaryRecord(
                    sceneId = "s1",
                    scene = scene,
                    action = "chat.scroll",
                    activeFrames = 100,
                    overBudgetFrames = 1,
                    exposures = 1,
                    actionCount = 1,
                    droppedCallbacks = 0,
                    maxFrameUs = 54_000L,
                    histogram = hist,
                )
            ),
            actions = listOf(PerformanceActionEvent(
                "s1", "chat.scroll", 1_001_000_000L, actionId = "a1", pane = "primary", source = "user",
                change = "viewport.moved", appliedNs = 1_002_000_000L, drawnNs = 1_004_000_000L,
                outcome = "drawn", frameStartNs = 1_002_000_000L, frameTotalUs = 54_000L, frameBudgetUs = 8_333L,
            )),
            spans = listOf(PerformanceSpanEvent("s1", "input.dispatch", "main", 1_002_000_000L, 1_026_000_000L, 7_000_000L, "touch-1", 19L)),
            slowFrames = listOf(
                PerformanceSlowFrameRecord(
                    sceneId = "s1",
                    monoNs = 1_002_000_000L,
                    budgetUs = 8_333L,
                    totalUs = 54_000L,
                    inputUs = 1_000L,
                    animationUs = 1_000L,
                    layoutMeasureUs = 39_000L,
                    drawUs = 3_000L,
                    syncUs = null,
                    commandIssueUs = null,
                    swapUs = null,
                    gpuUs = null,
                    unknownDelayUs = 4_000L,
                    firstDraw = false,
                )
            ),
            originalFrameCount = 100,
        )
        val json = JSONObject(raw)
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals("incident", json.getString("kind"))
        assertEquals(311, json.getJSONObject("build").getInt("versionCode"))
        val byScene = json.getJSONObject("frameSummary").getJSONArray("byScene").getJSONObject(0)
        assertEquals(100, byScene.getInt("activeFrames"))
        assertEquals(1, byScene.getInt("overBudgetFrames"))
        val hArr = byScene.getJSONArray("histogram")
        assertEquals(12, hArr.length())
        var sum = 0
        for (i in 0 until 12) sum += hArr.getInt(i)
        assertEquals(100, sum)
        val span = json.getJSONArray("spans").getJSONObject(0)
        assertEquals(7_000L, span.getLong("threadCpuUs"))
        assertEquals("touch-1", span.getString("inputId"))
        assertEquals(19L, span.getLong("deliveryAgeMs"))
        val action = json.getJSONArray("actions").getJSONObject(0)
        assertEquals("primary", action.getString("pane"))
        assertEquals(1000L, action.getLong("applyAfterUs"))
        assertEquals(3000L, action.getLong("drawAfterUs"))
        assertEquals("window_vsync", action.getString("frameMatch"))
        assertEquals(2000L, action.getLong("frameStartOffsetUs"))
        val sf = json.getJSONArray("slowFrames").getJSONObject(0)
        assertEquals(54_000L, sf.getLong("totalUs"))
        assertEquals(39_000L, sf.getLong("layoutMeasureUs"))
        assertTrue(sf.isNull("gpuUs"))
        assertEquals(4_000L, sf.getLong("unknownDelayUs"))
        assertFalse(sf.getBoolean("firstDraw"))
        assertFalse(raw.toByteArray(StandardCharsets.UTF_8).size > PerformanceReportSerializer.MAX_PAYLOAD_BYTES)
    }

    @Test
    fun serializerEnforces96KiBPayloadBudgetWhenSlowFramesAreHuge() {
        val hist = IntArray(PerformanceReportHistogram.BUCKET_COUNT)
        hist[7] = 1500
        val scene = PerformanceSceneSpec(
            form = "tablet",
            skin = "paper_journal",
            renderTier = "balanced",
            refreshRateHz = 120,
        )
        val hugeSlow = (0 until 1500).map { i ->
            PerformanceSlowFrameRecord(
                sceneId = "s1",
                monoNs = 1_000_000_000L + i * 20_000_000L,
                budgetUs = 8_333L,
                totalUs = 40_000L + i * 10L,
                inputUs = 1_000L,
                animationUs = 1_000L,
                layoutMeasureUs = 25_000L,
                drawUs = 4_000L,
                syncUs = 1_000L,
                commandIssueUs = 1_000L,
                swapUs = 1_000L,
                gpuUs = 2_000L,
            )
        }
        val raw = PerformanceReportSerializer.serialize(
            kind = "incident",
            build = PerformanceBuildInfo(311, "1.0.292"),
            installId = "inst-1",
            device = PerformanceDeviceInfo("Pad", "Xiaomi", 35),
            windowStartMonoNs = 1_000_000_000L,
            recoveredAtMonoNs = 31_000_000_000L,
            sceneSummaries = listOf(
                PerformanceSceneSummaryRecord("s1", scene, "chat.scroll", 1500, 1500, 1, 1, 0, 55_000L, hist)
            ),
            actions = emptyList(),
            spans = emptyList(),
            slowFrames = hugeSlow,
            originalFrameCount = 1500,
        )
        val bytes = raw.toByteArray(StandardCharsets.UTF_8).size
        assertTrue("Expected <= 96 KiB, got $bytes", bytes <= PerformanceReportSerializer.MAX_PAYLOAD_BYTES)
        val comp = JSONObject(raw).getJSONObject("completeness")
        assertEquals(1500, comp.getInt("originalFrames"))
        assertTrue(comp.getInt("retainedFrames") < 1500)
        assertEquals(1500, comp.getInt("observedSlowFrames"))
        assertEquals(1500 - comp.getInt("retainedFrames"), comp.getInt("omittedSlowFrames"))
        assertEquals("payload_budget", comp.getString("truncatedReason"))
    }
}
