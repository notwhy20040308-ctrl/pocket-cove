package com.lumi.agentpocket

import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolActivityExecutionOutputTest {

    @Test
    fun slowPreviewAndLiveReadsDoNotBlockAnotherActivityOrReplayAnOffset() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        fun activity(name: String) = ToolActivityExecutionController(this) { _, _, _ ->
            started.add(name)
            if (name != "tap") release.await()
            ToolActivityDetail(name, emptyList(), emptyList(), false)
        }
        val preview = activity("preview")
        val live = activity("live")
        val tapped = activity("tap")
        live.applyFetchedDetail(
            ToolActivityDetail("running", emptyList(), emptyList(), false,
                execution = ToolExecutionDetail(version = 1, state = "running")),
            includedOutput = true,
        )
        val thumbnail = launch(start = CoroutineStart.UNDISPATCHED) { preview.loadInitial(false) }
        val poll = launch(start = CoroutineStart.UNDISPATCHED) { live.pollNextLiveSlice() }
        val duplicate = launch(start = CoroutineStart.UNDISPATCHED) { live.pollNextLiveSlice() }
        val open = launch(start = CoroutineStart.UNDISPATCHED) { tapped.loadInitial(true) }
        try {
            assertEquals("tap", tapped.detail?.text)
            assertEquals(1, started.count { it == "live" })
            assertTrue(started.contains("preview"))
            assertTrue(duplicate.isCompleted)
        } finally {
            thumbnail.cancel()
            release.complete(Unit)
            poll.join()
            duplicate.join()
            thumbnail.join()
            open.join()
        }
        assertNull(preview.detail)
        assertEquals("live", live.detail?.text)
        assertFalse(live.loadingPage)
    }

    @Test
    fun buildActivityDetailPath_onlyAddsIncludeOutputWhenExpanded() {
        val collapsed = buildActivityDetailPath(
            sessionId = "codex:abc",
            activityId = "call_1",
            includeOutput = false,
            outputStream = "stdout",
            outputOffset = 1024L,
        )
        assertEquals(
            "/api/agents/sessions/codex%3Aabc/messages?view=activity&activityId=call_1",
            collapsed,
        )

        val expandedDefault = buildActivityDetailPath(
            sessionId = "codex:abc",
            activityId = "call_1",
            includeOutput = true,
        )
        assertEquals(
            "/api/agents/sessions/codex%3Aabc/messages?view=activity&activityId=call_1&includeOutput=1",
            expandedDefault,
        )

        val expandedPaged = buildActivityDetailPath(
            sessionId = "codex:abc",
            activityId = "call_1",
            includeOutput = true,
            outputStream = "stdout",
            outputOffset = 2048L,
        )
        assertEquals(
            "/api/agents/sessions/codex%3Aabc/messages?view=activity&activityId=call_1&includeOutput=1&outputStream=stdout&outputOffset=2048",
            expandedPaged,
        )
    }

    @Test
    fun parseToolActivityDetail_parsesExecutionAndPreservesLegacyFields() {
        val payload = JSONObject().apply {
            put("sessionId", "codex:1")
            put("activity", JSONObject().apply {
                put("id", "act_9")
                put("input", "python -c ...")
                put("output", "legacy summary")
                put("execution", JSONObject().apply {
                    put("version", 1)
                    put("state", "returned")
                    put("command", "python -c")
                    put("exitCode", 0)
                    put("inputTruncated", true)
                    put("streams", JSONArray().apply {
                        put(JSONObject().apply {
                            put("name", "combined")
                            put("format", "text")
                            put("totalBytes", 2211)
                        })
                        put(JSONObject().apply {
                            put("name", "result")
                            put("format", "json")
                            put("totalBytes", 24)
                        })
                    })
                    put("page", JSONObject().apply {
                        put("stream", "combined")
                        put("format", "text")
                        put("text", "ok line 1\nok line 2\n")
                        put("offset", 0)
                        put("endOffset", 20)
                        put("totalBytes", 2211)
                        put("previousOffset", JSONObject.NULL)
                        put("nextOffset", 20)
                        put("redacted", false)
                    })
                })
            })
        }

        val parsed = parseToolActivityDetail(payload, "codex:1", "act_9")
        assertTrue(parsed.text.contains("legacy summary"))
        val exec = parsed.execution
        assertNotNull(exec)
        assertEquals(1, exec!!.version)
        assertEquals("returned", exec.state)
        assertFalse(exec.isActive)
        assertEquals("python -c", exec.command)
        assertEquals(0, exec.exitCode)
        assertTrue(exec.inputTruncated)
        assertEquals(2, exec.streams.size)
        assertEquals("combined", exec.streams[0].name)
        assertEquals(2211L, exec.streams[0].totalBytes)
        val page = exec.page
        assertNotNull(page)
        assertEquals("combined", page!!.stream)
        assertEquals(0L, page.offset)
        assertEquals(20L, page.endOffset)
        assertNull(page.previousOffset)
        assertEquals(20L, page.nextOffset)
    }

    @Test
    fun mergeExecutionPage_handlesTailAppendEarlierPrependEmptyPollAndReset() {
        val page2 = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = "middle\n",
            offset = 6L,
            endOffset = 13L,
            totalBytes = 13L,
            previousOffset = 0L,
            nextOffset = null,
            redacted = false,
            reset = false,
        )
        val buf1 = mergeExecutionPage(null, page2)
        assertEquals("middle\n", buf1.text)
        assertEquals(6L, buf1.startOffset)
        assertEquals(13L, buf1.endOffset)

        // Prepend earlier page via previousOffset
        val page1 = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = "first\n",
            offset = 0L,
            endOffset = 6L,
            totalBytes = 13L,
            previousOffset = null,
            nextOffset = 6L,
            redacted = false,
            reset = false,
        )
        val buf2 = mergeExecutionPage(buf1, page1)
        assertEquals("first\nmiddle\n", buf2.text)
        assertEquals(0L, buf2.startOffset)
        assertEquals(13L, buf2.endOffset)
        assertNull(buf2.previousOffset)

        // Live tail follow via endOffset
        val page3 = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = "tail\n",
            offset = 13L,
            endOffset = 18L,
            totalBytes = 18L,
            previousOffset = 0L,
            nextOffset = null,
            redacted = false,
            reset = false,
        )
        val buf3 = mergeExecutionPage(buf2, page3)
        assertEquals("first\nmiddle\ntail\n", buf3.text)
        assertEquals(0L, buf3.startOffset)
        assertEquals(18L, buf3.endOffset)

        // Empty live poll keeps existing text intact
        val emptyPoll = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = "",
            offset = 18L,
            endOffset = 18L,
            totalBytes = 18L,
            previousOffset = 0L,
            nextOffset = null,
            redacted = false,
            reset = false,
        )
        val buf4 = mergeExecutionPage(buf3, emptyPoll)
        assertEquals("first\nmiddle\ntail\n", buf4.text)
        assertEquals(18L, buf4.endOffset)

        // Out-of-range reset replaces cleanly
        val resetPage = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = "fresh\n",
            offset = 0L,
            endOffset = 6L,
            totalBytes = 6L,
            previousOffset = null,
            nextOffset = null,
            redacted = false,
            reset = true,
        )
        val buf5 = mergeExecutionPage(buf4, resetPage)
        assertEquals("fresh\n", buf5.text)
        assertEquals(0L, buf5.startOffset)
        assertEquals(6L, buf5.endOffset)
    }

    @Test
    fun mergeExecutionPage_unionsOverlappingBackwardPageWithoutDroppingTail() {
        val fullBytes = ByteArray(20_000) { idx -> ('a'.code + (idx % 26)).toByte() }
        val fullText = String(fullBytes, Charsets.UTF_8)
        val latestSlice = String(fullBytes.copyOfRange(3616, 20_000), Charsets.UTF_8)
        val earlierSlice = String(fullBytes.copyOfRange(0, 16_384), Charsets.UTF_8)

        val latestPage = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = latestSlice,
            offset = 3616L,
            endOffset = 20_000L,
            totalBytes = 20_000L,
            previousOffset = 0L,
            nextOffset = null,
            redacted = false,
            reset = false,
        )
        val earlierPage = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = earlierSlice,
            offset = 0L,
            endOffset = 16_384L,
            totalBytes = 20_000L,
            previousOffset = null,
            nextOffset = 16_384L,
            redacted = false,
            reset = false,
        )

        val mergedLatestThenEarlier = mergeExecutionPage(mergeExecutionPage(null, latestPage), earlierPage)
        assertEquals(0L, mergedLatestThenEarlier.startOffset)
        assertEquals(20_000L, mergedLatestThenEarlier.endOffset)
        assertEquals(20_000L, mergedLatestThenEarlier.totalBytes)
        assertEquals(20_000, mergedLatestThenEarlier.text.toByteArray(Charsets.UTF_8).size)
        assertEquals(fullText, mergedLatestThenEarlier.text)
        assertNull(mergedLatestThenEarlier.previousOffset)
        assertNull(mergedLatestThenEarlier.nextOffset)
        assertTrue(mergedLatestThenEarlier.isComplete)

        // Reverse order (A->B vs B->A) yields the exact same union.
        val mergedEarlierThenLatest = mergeExecutionPage(mergeExecutionPage(null, earlierPage), latestPage)
        assertEquals(mergedLatestThenEarlier, mergedEarlierThenLatest)

        // Idempotent containment: re-applying an already-covered slice keeps full union intact.
        val containedSlice = ToolExecutionPage(
            stream = "stdout",
            format = "text",
            text = String(fullBytes.copyOfRange(3616, 16_384), Charsets.UTF_8),
            offset = 3616L,
            endOffset = 16_384L,
            totalBytes = 20_000L,
            previousOffset = 0L,
            nextOffset = 16_384L,
            redacted = false,
            reset = false,
        )
        val afterContained = mergeExecutionPage(mergedLatestThenEarlier, containedSlice)
        assertEquals(mergedLatestThenEarlier, afterContained)
    }

    @Test
    fun mergeExecutionPage_handlesMultibyteUtf8ChineseTextAcrossOverlappingPages() {
        val fullText = buildString {
            for (i in 0 until 120) {
                append("日志行-")
                append(i.toString().padStart(3, '0'))
                append("：中文输出验证✓\n")
            }
        }
        val fullBytes = fullText.toByteArray(Charsets.UTF_8)
        // Pick exact UTF-8 character boundaries for two overlapping windows [0, splitEnd) and [splitStart, total).
        val prefixText = fullText.substring(0, fullText.length * 3 / 4)
        val overlapStartChar = fullText.length / 3
        val splitStart = fullText.substring(0, overlapStartChar).toByteArray(Charsets.UTF_8).size
        val splitEnd = prefixText.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected genuine overlap", splitStart in 1 until splitEnd)
        assertTrue("Expected tail beyond first page", splitEnd < fullBytes.size)

        val total = fullBytes.size.toLong()
        val firstPage = ToolExecutionPage(
            stream = "combined",
            format = "text",
            text = String(fullBytes.copyOfRange(0, splitEnd), Charsets.UTF_8),
            offset = 0L,
            endOffset = splitEnd.toLong(),
            totalBytes = total,
            previousOffset = null,
            nextOffset = splitEnd.toLong(),
            redacted = false,
            reset = false,
        )
        val secondPage = ToolExecutionPage(
            stream = "combined",
            format = "text",
            text = String(fullBytes.copyOfRange(splitStart, fullBytes.size), Charsets.UTF_8),
            offset = splitStart.toLong(),
            endOffset = total,
            totalBytes = total,
            previousOffset = 0L,
            nextOffset = null,
            redacted = false,
            reset = false,
        )

        val backwardUnion = mergeExecutionPage(mergeExecutionPage(null, secondPage), firstPage)
        assertEquals(0L, backwardUnion.startOffset)
        assertEquals(total, backwardUnion.endOffset)
        assertEquals(fullText, backwardUnion.text)
        assertFalse(backwardUnion.text.contains('\uFFFD'))
        assertTrue(backwardUnion.isComplete)

        val forwardUnion = mergeExecutionPage(mergeExecutionPage(null, firstPage), secondPage)
        assertEquals(backwardUnion, forwardUnion)
    }

    @Test
    fun executionController_recoversPerStreamAndPaginationErrorsWithoutLosingLoadedBuffers() = runBlocking {
        val streams = listOf(
            ToolExecutionStream(name = "stdout", format = "text", totalBytes = 20L),
            ToolExecutionStream(name = "stderr", format = "text", totalBytes = 9L),
        )
        var failStderr = true
        var failStdoutEarlier = true
        val requestedCalls = mutableListOf<Triple<Boolean, String?, Long?>>()

        val controller = ToolActivityExecutionController(
            scope = this,
            fetchDetail = { includeOutput, stream, offset ->
                requestedCalls.add(Triple(includeOutput, stream, offset))
                when (stream) {
                    "stderr" -> {
                        if (failStderr) throw RuntimeException("stderr timeout")
                        ToolActivityDetail(
                            text = "",
                            images = emptyList(),
                            children = emptyList(),
                            childrenTruncated = false,
                            execution = ToolExecutionDetail(
                                version = 1,
                                state = "returned",
                                streams = streams,
                                page = ToolExecutionPage(
                                    stream = "stderr",
                                    format = "text",
                                    text = "err line\n",
                                    offset = 0L,
                                    endOffset = 9L,
                                    totalBytes = 9L,
                                    previousOffset = null,
                                    nextOffset = null,
                                    redacted = false,
                                    reset = false,
                                ),
                            ),
                        )
                    }
                    "stdout" -> {
                        if (offset == 0L && failStdoutEarlier) throw RuntimeException("paging failed")
                        ToolActivityDetail(
                            text = "",
                            images = emptyList(),
                            children = emptyList(),
                            childrenTruncated = false,
                            execution = ToolExecutionDetail(
                                version = 1,
                                state = "returned",
                                streams = streams,
                                page = ToolExecutionPage(
                                    stream = "stdout",
                                    format = "text",
                                    text = "0123456789",
                                    offset = 0L,
                                    endOffset = 10L,
                                    totalBytes = 20L,
                                    previousOffset = null,
                                    nextOffset = 10L,
                                    redacted = false,
                                    reset = false,
                                ),
                            ),
                        )
                    }
                    else -> ToolActivityDetail(
                        text = "",
                        images = emptyList(),
                        children = emptyList(),
                        childrenTruncated = false,
                        execution = ToolExecutionDetail(
                            version = 1,
                            state = "returned",
                            streams = streams,
                            page = ToolExecutionPage(
                                stream = "stdout",
                                format = "text",
                                text = "abcdefghij",
                                offset = 10L,
                                endOffset = 20L,
                                totalBytes = 20L,
                                previousOffset = 0L,
                                nextOffset = null,
                                redacted = false,
                                reset = false,
                            ),
                        ),
                    )
                }
            },
        )

        controller.loadInitial(includeOutput = true)
        assertEquals("stdout", controller.selectedStream)
        assertEquals("abcdefghij", controller.streamBuffers["stdout"]?.text)

        // Switching to stderr fails first time: stderr shows error while stdout stays intact.
        controller.selectStream("stderr")
        controller.awaitPendingRequests()
        assertEquals("stderr", controller.selectedStream)
        assertEquals(true, controller.streamErrors["stderr"])
        assertNull(controller.streamBuffers["stderr"])
        assertEquals("abcdefghij", controller.streamBuffers["stdout"]?.text)
        assertFalse(controller.loadingPage)

        // Retrying stderr clears error and populates stderr buffer.
        failStderr = false
        controller.retryStream("stderr")
        controller.awaitPendingRequests()
        assertTrue(controller.streamErrors["stderr"] != true)
        assertEquals("err line\n", controller.streamBuffers["stderr"]?.text)
        assertEquals("abcdefghij", controller.streamBuffers["stdout"]?.text)

        // Pagination error on stdout preserves already-loaded stdout buffer and retries the failed offset.
        controller.selectStream("stdout")
        controller.loadEarlier("stdout", 0L)
        controller.awaitPendingRequests()
        assertEquals(true, controller.streamErrors["stdout"])
        assertEquals("abcdefghij", controller.streamBuffers["stdout"]?.text)

        failStdoutEarlier = false
        controller.retryStream("stdout")
        controller.awaitPendingRequests()
        assertTrue(controller.streamErrors["stdout"] != true)
        assertEquals("0123456789abcdefghij", controller.streamBuffers["stdout"]?.text)
        assertEquals(Triple(true, "stdout", 0L), requestedCalls.last())
    }

    @Test
    fun executionController_surfacesOutputUpgradeErrorWhilePreservingPreviewImages() = runBlocking {
        val previewImage = PocketModels.RichMediaRef(
            0, 0, "image", "Screenshot", "media_1", "rev_1", "", 0L, null, "", true
        )
        var failUpgrade = true

        val controller = ToolActivityExecutionController(
            scope = this,
            fetchDetail = { includeOutput, _, _ ->
                if (!includeOutput) {
                    ToolActivityDetail(
                        text = "preview",
                        images = listOf(previewImage),
                        children = emptyList(),
                        childrenTruncated = false,
                        execution = null,
                    )
                } else {
                    if (failUpgrade) throw RuntimeException("upgrade 502")
                    ToolActivityDetail(
                        text = "preview",
                        images = listOf(previewImage),
                        children = emptyList(),
                        childrenTruncated = false,
                        execution = ToolExecutionDetail(
                            version = 1,
                            state = "returned",
                            streams = listOf(ToolExecutionStream("stdout", "text", 9L)),
                            page = ToolExecutionPage(
                                stream = "stdout",
                                format = "text",
                                text = "upgraded\n",
                                offset = 0L,
                                endOffset = 9L,
                                totalBytes = 9L,
                                previousOffset = null,
                                nextOffset = null,
                                redacted = false,
                                reset = false,
                            ),
                        ),
                    )
                }
            },
        )

        controller.loadInitial(includeOutput = false)
        assertEquals(1, controller.detail?.images?.size)
        assertFalse(controller.loadedWithOutput)
        assertFalse(controller.error)
        assertFalse(controller.outputUpgradeError)

        // Upgrade fails: preview images stay intact and outputUpgradeError flips true.
        controller.loadInitial(includeOutput = true)
        assertFalse(controller.error)
        assertTrue(controller.outputUpgradeError)
        assertFalse(controller.loadedWithOutput)
        assertEquals(1, controller.detail?.images?.size)

        // Retry upgrade clears flag, bumps attempt, and loads execution output cleanly.
        failUpgrade = false
        val previousAttempt = controller.attempt
        controller.retryOutputUpgrade()
        assertFalse(controller.outputUpgradeError)
        assertEquals(previousAttempt + 1, controller.attempt)

        controller.loadInitial(includeOutput = true)
        assertTrue(controller.loadedWithOutput)
        assertFalse(controller.outputUpgradeError)
        assertEquals("upgraded\n", controller.streamBuffers["stdout"]?.text)
    }

    @Test
    fun executionController_deduplicatesSameCursorPollAndManualNextAndPreservesOutOfOrderUnion() = runBlocking {
        val streams = listOf(ToolExecutionStream("stdout", "text", 15L))
        val pollStarted = CompletableDeferred<Unit>()
        val pollGate = CompletableDeferred<ToolActivityDetail>()
        val earlierStarted = CompletableDeferred<Unit>()
        val earlierGate = CompletableDeferred<ToolActivityDetail>()
        val recordedOffsets = mutableListOf<Long?>()

        val controller = ToolActivityExecutionController(
            scope = this,
            fetchDetail = { _, _, offset ->
                recordedOffsets.add(offset)
                when (offset) {
                    null -> ToolActivityDetail(
                        text = "",
                        images = emptyList(),
                        children = emptyList(),
                        childrenTruncated = false,
                        execution = ToolExecutionDetail(
                            version = 1,
                            state = "running",
                            streams = streams,
                            page = ToolExecutionPage(
                                stream = "stdout",
                                format = "text",
                                text = "56789",
                                offset = 5L,
                                endOffset = 10L,
                                totalBytes = 15L,
                                previousOffset = 0L,
                                nextOffset = 10L,
                                redacted = false,
                                reset = false,
                            ),
                        ),
                    )
                    10L -> {
                        pollStarted.complete(Unit)
                        pollGate.await()
                    }
                    0L -> {
                        earlierStarted.complete(Unit)
                        earlierGate.await()
                    }
                    else -> error("Unexpected offset $offset")
                }
            },
        )

        controller.loadInitial(includeOutput = true)
        assertEquals("56789", controller.streamBuffers["stdout"]?.text)

        // Start live poll at endOffset = 10L.
        val pollJob = launch { controller.pollNextLiveSlice() }
        pollStarted.await()
        assertTrue(controller.loadingPage)
        assertTrue("stdout" in controller.loadingStreams)

        // Manual loadNext for the exact same cursor (10L) must deduplicate cleanly.
        controller.loadNext("stdout", 10L)
        assertEquals(1, recordedOffsets.count { it == 10L })

        // Concurrent loadEarlier for a different cursor (0L) runs alongside the poll.
        controller.loadEarlier("stdout", 0L)
        earlierStarted.await()
        assertEquals(1, recordedOffsets.count { it == 0L })

        // Complete poll (seq 1) FIRST while earlier (seq 2) is still in-flight: loadingStreams stays active for seq 2.
        pollGate.complete(
            ToolActivityDetail(
                text = "",
                images = emptyList(),
                children = emptyList(),
                childrenTruncated = false,
                execution = ToolExecutionDetail(
                    version = 1,
                    state = "running",
                    streams = streams,
                    page = ToolExecutionPage(
                        stream = "stdout",
                        format = "text",
                        text = "abcde",
                        offset = 10L,
                        endOffset = 15L,
                        totalBytes = 15L,
                        previousOffset = 0L,
                        nextOffset = null,
                        redacted = false,
                        reset = false,
                    ),
                ),
            )
        )
        pollJob.join()
        assertEquals("56789abcde", controller.streamBuffers["stdout"]?.text)
        assertTrue("Newer earlier request must keep loadingStreams active", "stdout" in controller.loadingStreams)

        // Now complete earlier (seq 2): union covers [0, 15) and loading clears cleanly.
        earlierGate.complete(
            ToolActivityDetail(
                text = "",
                images = emptyList(),
                children = emptyList(),
                childrenTruncated = false,
                execution = ToolExecutionDetail(
                    version = 1,
                    state = "running",
                    streams = streams,
                    page = ToolExecutionPage(
                        stream = "stdout",
                        format = "text",
                        text = "01234",
                        offset = 0L,
                        endOffset = 5L,
                        totalBytes = 15L,
                        previousOffset = null,
                        nextOffset = 5L,
                        redacted = false,
                        reset = false,
                    ),
                ),
            )
        )
        controller.awaitPendingRequests()
        val finalBuf = controller.streamBuffers["stdout"]!!
        assertEquals(0L, finalBuf.startOffset)
        assertEquals(15L, finalBuf.endOffset)
        assertEquals("0123456789abcde", finalBuf.text)
        assertNull(finalBuf.previousOffset)
        assertNull(finalBuf.nextOffset)
        assertTrue(finalBuf.isComplete)
        assertFalse(controller.loadingPage)
        assertTrue(controller.loadingStreams.isEmpty())
    }

    @Test
    fun formatExecutionOutputText_prettyPrintsCompleteJsonOnly() {
        val complete = ToolExecutionStreamBuffer(
            stream = "result",
            format = "json",
            startOffset = 0L,
            endOffset = 16L,
            totalBytes = 16L,
            previousOffset = null,
            nextOffset = null,
            text = """{"ok":true,"n":3}""",
            redacted = false,
        )
        val pretty = formatExecutionOutputText(complete)
        assertTrue("Complete json stream should be pretty printed", pretty.contains("\n"))

        val split = complete.copy(startOffset = 4L, previousOffset = 0L, text = """"ok":true""")
        assertEquals(""""ok":true""", formatExecutionOutputText(split))
    }

    @Test
    fun computeStickyMarginOffsetPx_pinsWithinBubbleBounds() {
        // Bubble starts below ceiling -> offset stays 0
        assertEquals(
            0f,
            computeStickyMarginOffsetPx(
                containerTopInRootPx = 320f,
                containerHeightPx = 1200,
                railHeightPx = 140,
                viewportTopInRootPx = 0f,
                stickyTopInsetPx = 180f,
            ),
            0.01f,
        )
        // Tall bubble scrolled partway past ceiling -> pins right below top bar
        assertEquals(
            630f,
            computeStickyMarginOffsetPx(
                containerTopInRootPx = -450f,
                containerHeightPx = 1200,
                railHeightPx = 140,
                viewportTopInRootPx = 0f,
                stickyTopInsetPx = 180f,
            ),
            0.01f,
        )
        // Tall bubble nearly off-screen -> clamps to containerHeight - railHeight
        assertEquals(
            1060f,
            computeStickyMarginOffsetPx(
                containerTopInRootPx = -980f,
                containerHeightPx = 1200,
                railHeightPx = 140,
                viewportTopInRootPx = 0f,
                stickyTopInsetPx = 180f,
            ),
            0.01f,
        )
        // Short bubble shorter than rail -> 0f
        assertEquals(
            0f,
            computeStickyMarginOffsetPx(
                containerTopInRootPx = -100f,
                containerHeightPx = 100,
                railHeightPx = 140,
                viewportTopInRootPx = 0f,
                stickyTopInsetPx = 180f,
            ),
            0.01f,
        )
    }

    @Test
    fun nightGlassPalettesShareCalmCarbonObsidianSurfacesWithDistinctAccents() {
        val mint = GlassMaterialSource.resolve(night = true, palette = "mint")
        val sky = GlassMaterialSource.resolve(night = true, palette = "sky")
        val cream = GlassMaterialSource.resolve(night = true, palette = "cream")
        // Unified calm low-saturation carbon-obsidian backdrop & surfaces prevent clashing green/navy modals (P-2OL)
        assertEquals(mint.backdropBaseTop, sky.backdropBaseTop)
        assertEquals(sky.backdropBaseTop, cream.backdropBaseTop)
        assertEquals(mint.bodyTop, sky.bodyTop)
        assertNotEquals(mint.accent, sky.accent)
        assertNotEquals(sky.accent, cream.accent)
        assertTrue(resolveGlassTouchLumenSpec(night = true, enabled = true, paper = false).enabled)
    }

    @Test
    fun parseToolActivityDetail_distinguishesWriteAddAndUpdateFileOps() {
        val writePayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_write")
                put("name", "write_file")
                put("input", "src/NewFeature.kt")
                put("hasDiff", true)
            })
        }
        val writeDetail = parseToolActivityDetail(writePayload, "antigravity:s1", "act_write")
        assertEquals(1, writeDetail.children.size)
        assertEquals(ToolActivityChildFileOp.Write, writeDetail.children.first().fileOp)
        assertEquals("write", writeDetail.children.first().fileOpWireValue())
        assertEquals("src/NewFeature.kt", writeDetail.children.first().target)

        val writeToFilePayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_write_to")
                put("op", JSONObject.NULL)
                put("tool", "WRITE_TO_FILE")
                put("target", "src/Another.kt")
                put("hasDiff", true)
            })
        }
        val writeToFileDetail = parseToolActivityDetail(writeToFilePayload, "antigravity:s1", "act_write_to")
        assertEquals(ToolActivityChildFileOp.Write, writeToFileDetail.children.single().fileOp)

        val titleWritePayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_title_write_zh")
                put("title", "写入 config.json")
                put("input", "config.json")
                put("hasDiff", true)
            })
        }
        val titleWriteDetail = parseToolActivityDetail(titleWritePayload, "antigravity:s1", "act_title_write_zh")
        assertEquals(ToolActivityChildFileOp.Write, titleWriteDetail.children.single().fileOp)

        val explicitAddPayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_explicit_add")
                put("op", "add")
                put("input", "src/BrandNew.kt")
                put("hasDiff", true)
            })
        }
        val explicitAddDetail = parseToolActivityDetail(explicitAddPayload, "antigravity:s1", "act_explicit_add")
        assertEquals(ToolActivityChildFileOp.Add, explicitAddDetail.children.single().fileOp)
        assertEquals("add", explicitAddDetail.children.single().fileOpWireValue())

        val titleAddPayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_title_add")
                put("title", "新建 README.md")
                put("input", "README.md")
                put("hasDiff", true)
            })
        }
        val titleAddDetail = parseToolActivityDetail(titleAddPayload, "antigravity:s1", "act_title_add")
        assertEquals(ToolActivityChildFileOp.Add, titleAddDetail.children.single().fileOp)

        val editPayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_edit")
                put("name", "edit_file")
                put("input", "src/Existing.kt")
                put("hasDiff", true)
            })
        }
        val editDetail = parseToolActivityDetail(editPayload, "antigravity:s1", "act_edit")
        assertEquals(1, editDetail.children.size)
        assertEquals(ToolActivityChildFileOp.Update, editDetail.children.first().fileOp)

        val explicitUpdateOnWritePayload = JSONObject().apply {
            put("sessionId", "antigravity:s1")
            put("activity", JSONObject().apply {
                put("id", "act_overwrite")
                put("name", "write_file")
                put("op", "update")
                put("input", "src/Existing.kt")
                put("hasDiff", true)
            })
        }
        val explicitUpdateDetail = parseToolActivityDetail(explicitUpdateOnWritePayload, "antigravity:s1", "act_overwrite")
        assertEquals(ToolActivityChildFileOp.Update, explicitUpdateDetail.children.single().fileOp)
    }

    @Test
    fun parseToolExecutionAndMergeExecutionPage_handleNullStreamsExitCodesEmptyTextAndNegativeOffsets() {
        val payload = JSONObject().apply {
            put("sessionId", "codex:edge")
            put("activity", JSONObject().apply {
                put("id", "act_edge")
                put("execution", JSONObject().apply {
                    put("state", "failed")
                    put("exitCode", 127)
                    put("streams", JSONObject.NULL)
                    put("page", JSONObject().apply {
                        put("stream", "stderr")
                        put("text", JSONObject.NULL)
                        put("offset", -10)
                        put("endOffset", -5)
                        put("totalBytes", -1)
                        put("previousOffset", -2)
                        put("nextOffset", -3)
                    })
                })
            })
        }

        val parsed = parseToolActivityDetail(payload, "codex:edge", "act_edge")
        val exec = parsed.execution!!
        assertEquals(127, exec.exitCode)
        assertEquals(1, exec.streams.size)
        assertEquals("stderr", exec.streams.single().name)
        val page = exec.page!!
        assertEquals("", page.text)
        assertEquals(0L, page.offset)
        assertEquals(0L, page.endOffset)
        assertEquals(0L, page.totalBytes)
        assertNull(page.previousOffset)
        assertNull(page.nextOffset)

        val nullExitPayload = JSONObject().apply {
            put("sessionId", "codex:edge")
            put("activity", JSONObject().apply {
                put("id", "act_null_exit")
                put("execution", JSONObject().apply {
                    put("state", "running")
                    put("exitCode", JSONObject.NULL)
                })
            })
        }
        val nullExitExec = parseToolActivityDetail(nullExitPayload, "codex:edge", "act_null_exit").execution!!
        assertNull(nullExitExec.exitCode)
        assertTrue(nullExitExec.isActive)
        assertTrue(nullExitExec.streams.isEmpty())

        val clamped = mergeExecutionPage(
            existing = null,
            page = ToolExecutionPage(
                stream = "stdout",
                format = "text",
                text = "",
                offset = -8L,
                endOffset = -2L,
                totalBytes = -1L,
                previousOffset = -4L,
                nextOffset = -1L,
                redacted = false,
                reset = false,
            ),
        )
        assertEquals(0L, clamped.startOffset)
        assertEquals(0L, clamped.endOffset)
        assertEquals(0L, clamped.totalBytes)
        assertNull(clamped.previousOffset)
        assertNull(clamped.nextOffset)
    }
}
