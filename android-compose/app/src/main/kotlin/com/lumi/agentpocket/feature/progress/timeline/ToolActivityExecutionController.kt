package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val LIVE_EXECUTION_POLL_INTERVAL_MS = 1200L
private const val DEFAULT_STREAM_KEY = "__default__"

@Stable
internal class ToolActivityExecutionController(
    private val scope: CoroutineScope,
    private val fetchDetail: suspend (includeOutput: Boolean, outputStream: String?, outputOffset: Long?) -> ToolActivityDetail,
) {
    constructor(
        context: Context,
        sessionId: String,
        activityId: String,
        scope: CoroutineScope,
        fetchDetail: suspend (includeOutput: Boolean, outputStream: String?, outputOffset: Long?) -> ToolActivityDetail = { includeOutput, stream, offset ->
            fetchActivityDetail(context, sessionId, activityId, includeOutput, stream, offset)
        },
    ) : this(scope = scope, fetchDetail = fetchDetail)

    var detail by mutableStateOf<ToolActivityDetail?>(null)
        private set
    var error by mutableStateOf(false)
        private set
    var outputUpgradeError by mutableStateOf(false)
        private set
    var streamErrors by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set
    var loadedWithOutput by mutableStateOf(false)
        private set
    var selectedStream by mutableStateOf<String?>(null)
        private set
    var streamBuffers by mutableStateOf<Map<String, ToolExecutionStreamBuffer>>(emptyMap())
        private set
    var loadingStreams by mutableStateOf<Set<String>>(emptySet())
        private set
    val loadingPage: Boolean
        get() = loadingStreams.isNotEmpty()
    var attempt by mutableIntStateOf(0)
        private set

    private var nextRequestSeq = 0L
    private val inFlightByStream = mutableMapOf<String, Pair<Long, Long?>>()
    private val activeJobs = mutableSetOf<Job>()
    private val failedOffsets = mutableMapOf<String, Long?>()

    private fun streamKeyFor(streamName: String?): String =
        streamName?.takeIf(String::isNotBlank) ?: DEFAULT_STREAM_KEY

    private fun beginStreamRequest(streamKey: String, outputOffset: Long?): Long? {
        val active = inFlightByStream[streamKey]
        if (active != null && active.second == outputOffset) {
            return null
        }
        val seq = ++nextRequestSeq
        inFlightByStream[streamKey] = seq to outputOffset
        loadingStreams = loadingStreams + streamKey
        return seq
    }

    private fun endStreamRequest(streamKey: String, seq: Long) {
        val active = inFlightByStream[streamKey]
        if (active != null && active.first == seq) {
            inFlightByStream.remove(streamKey)
            loadingStreams = loadingStreams - streamKey
        }
    }

    fun retry() {
        error = false
        outputUpgradeError = false
        attempt++
    }

    fun retryOutputUpgrade() {
        outputUpgradeError = false
        attempt++
    }

    fun retryStream(streamName: String) {
        if (streamName.isBlank()) return
        selectedStream = streamName
        if (streamErrors[streamName] == true) {
            streamErrors = streamErrors - streamName
        }
        val retryOffset = failedOffsets.remove(streamName)
        requestPage(outputStream = streamName, outputOffset = retryOffset)
    }

    fun cancelActivePageJob() {
        val jobs = activeJobs.toList()
        activeJobs.clear()
        jobs.forEach { it.cancel() }
        inFlightByStream.clear()
        loadingStreams = emptySet()
    }

    internal suspend fun awaitPendingRequests() {
        while (true) {
            val pending = activeJobs.toList()
            if (pending.isEmpty()) break
            pending.forEach { it.join() }
        }
    }

    fun applyFetchedDetail(fetched: ToolActivityDetail, includedOutput: Boolean) {
        detail = fetched
        error = false
        if (includedOutput) {
            loadedWithOutput = true
            outputUpgradeError = false
        }
        val execution = fetched.execution ?: return
        val page = execution.page
        if (page != null) {
            val merged = mergeExecutionPage(streamBuffers[page.stream], page)
            streamBuffers = streamBuffers + (page.stream to merged)
            if (streamErrors[page.stream] == true) {
                streamErrors = streamErrors - page.stream
            }
            failedOffsets.remove(page.stream)
            if (selectedStream == null || execution.streams.none { it.name == selectedStream }) {
                selectedStream = page.stream
            }
        } else if (selectedStream == null && execution.streams.isNotEmpty()) {
            selectedStream = execution.streams.first().name
        }
    }

    fun selectStream(streamName: String) {
        if (streamName.isBlank()) return
        selectedStream = streamName
        if (streamErrors[streamName] == true) {
            retryStream(streamName)
            return
        }
        if (streamBuffers.containsKey(streamName)) return
        requestPage(outputStream = streamName, outputOffset = null)
    }

    fun loadEarlier(streamName: String, previousOffset: Long) {
        if (previousOffset < 0L) return
        requestPage(outputStream = streamName, outputOffset = previousOffset)
    }

    fun loadNext(streamName: String, nextOffset: Long) {
        if (nextOffset < 0L) return
        requestPage(outputStream = streamName, outputOffset = nextOffset)
    }

    private fun requestPage(outputStream: String, outputOffset: Long?) {
        if (!scope.isActive) return
        val streamKey = streamKeyFor(outputStream)
        val mySeq = beginStreamRequest(streamKey, outputOffset) ?: return
        if (streamErrors[outputStream] == true) {
            streamErrors = streamErrors - outputStream
        }
        val job = scope.launch {
            try {
                val fetched = fetchDetail(true, outputStream, outputOffset)
                applyFetchedDetail(fetched, includedOutput = true)
                if (streamErrors[outputStream] == true) {
                    streamErrors = streamErrors - outputStream
                }
                failedOffsets.remove(outputStream)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Keep already-read buffers intact while surfacing per-stream retry.
                streamErrors = streamErrors + (outputStream to true)
                failedOffsets[outputStream] = outputOffset
            } finally {
                coroutineContext[Job]?.let(activeJobs::remove)
                endStreamRequest(streamKey, mySeq)
            }
        }
        if (!job.isCompleted) {
            activeJobs.add(job)
            job.invokeOnCompletion {
                activeJobs.remove(job)
            }
        }
    }

    suspend fun loadInitial(includeOutput: Boolean) {
        error = false
        if (includeOutput) {
            outputUpgradeError = false
        }
        val requestedStream = if (includeOutput) selectedStream else null
        if (requestedStream != null && streamErrors[requestedStream] == true) {
            streamErrors = streamErrors - requestedStream
        }
        try {
            val fetched = fetchDetail(includeOutput, requestedStream, null)
            applyFetchedDetail(fetched, includedOutput = includeOutput)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (detail == null) {
                error = true
            } else if (includeOutput && !loadedWithOutput) {
                outputUpgradeError = true
            }
            if (requestedStream != null) {
                streamErrors = streamErrors + (requestedStream to true)
                failedOffsets[requestedStream] = null
            }
        }
    }

    suspend fun pollNextLiveSlice() {
        val execution = detail?.execution ?: return
        if (!execution.isActive) return
        val streamName = selectedStream
            ?.takeIf { candidate -> execution.streams.isEmpty() || execution.streams.any { it.name == candidate } }
            ?: execution.page?.stream
            ?: execution.streams.firstOrNull()?.name
        val currentEndOffset = streamName?.let { streamBuffers[it]?.endOffset }
        val streamKey = streamKeyFor(streamName)
        val mySeq = beginStreamRequest(streamKey, currentEndOffset) ?: return
        try {
            val fetched = fetchDetail(true, streamName, currentEndOffset)
            applyFetchedDetail(fetched, includedOutput = true)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Preserve already-read output across transient poll failures.
        } finally {
            endStreamRequest(streamKey, mySeq)
        }
    }
}

@Composable
internal fun rememberToolActivityExecutionController(
    context: Context,
    sessionId: String,
    row: LiveToolActivity,
    open: Boolean,
    preview: Boolean,
    available: Boolean,
): ToolActivityExecutionController {
    val scope = rememberCoroutineScope()
    val controller = remember(sessionId, row.id) {
        ToolActivityExecutionController(
            context = context,
            sessionId = sessionId,
            activityId = row.id,
            scope = scope,
        )
    }

    val loadDetail = available && (open || preview)
    LaunchedEffect(controller, open, loadDetail, controller.attempt, row.state, row.exitCode) {
        if (!open) {
            controller.cancelActivePageJob()
        }
        if (!loadDetail) return@LaunchedEffect
        val existing = controller.detail
        val needsImagesRefresh = existing?.images.orEmpty().any { it.isExpired(System.currentTimeMillis()) }
        val needsOutputUpgrade = open && !controller.loadedWithOutput
        val stateChangedWhileOpen = open && existing?.execution != null &&
            existing.execution.state != row.state
        if (existing == null || needsImagesRefresh || needsOutputUpgrade || stateChangedWhileOpen) {
            controller.loadInitial(includeOutput = open)
        }
    }

    val isLiveExecution = open && available && (controller.detail?.execution?.isActive == true)
    LaunchedEffect(controller, isLiveExecution, controller.selectedStream) {
        if (!isLiveExecution) return@LaunchedEffect
        while (true) {
            delay(LIVE_EXECUTION_POLL_INTERVAL_MS)
            if (controller.detail?.execution?.isActive != true) break
            if (!controller.loadingPage) {
                controller.pollNextLiveSlice()
            }
        }
    }

    return controller
}
