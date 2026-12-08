package com.lumi.agentpocket

import android.view.View
import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.WeakHashMap
import kotlin.coroutines.resume

internal val LocalStreamViewport = staticCompositionLocalOf<StreamViewportController?> { null }

internal data class StreamViewportInput(
    val process: StreamPolicy.Process,
    val pureReading: Boolean,
    val reduceMotion: Boolean,
    val bottomInsetPx: Float,
    val jumpClearancePx: Int,
    val topInsetPx: Float,
    val loading: Boolean,
    val hasOlder: Boolean,
    val loadOlder: () -> Unit,
    val loadAnchor: (String, (Boolean) -> Unit) -> Unit,
    val quoteUnavailable: () -> Unit
)

internal data class StreamOutlineRequest(val sessionId: String, val openNonce: Long, val nonce: Long, val id: String)

private data class HeldStreamWindow(val turns: List<PocketModels.TurnNode>, val active: Boolean)

internal class StreamViewportMemory {
    var handledOutline: StreamOutlineRequest? = null
    var processFrame by mutableStateOf<SemanticStreamFrame?>(null)
}

private val streamViewportMemory = WeakHashMap<ChatContinuity, StreamViewportMemory>()

@Composable
private fun rememberStreamViewportMemory(continuity: ChatContinuity): StreamViewportMemory =
    remember(continuity) { streamViewportMemory.getOrPut(continuity) { StreamViewportMemory() } }

@Composable
internal fun rememberStreamProcessEntries(continuity: ChatContinuity, replyId: String): List<PocketModels.TurnNode> {
    val frame = rememberStreamViewportMemory(continuity).processFrame
    return remember(frame, replyId) { frame?.processDetailEntries(replyId).orEmpty() }
}

private const val STREAM_WIDTH_SETTLE_MS = 120L

/** Keeps the anchor from the first measured width until the latest layout is placed. */
internal class StreamWidthReflow {
    private var measuredWidth: Int? = null
    private var placedWidth: Int? = null
    private var bottomInsetPx = 0f
    private var revision = 0L
    private var placedRevision = 0L
    var anchor: ReadingAnchor? = null
        private set

    fun beforeMeasure(width: Int, nextBottomInsetPx: Float, capture: (Float) -> ReadingAnchor?) {
        val previousWidth = measuredWidth
        if (previousWidth != width) {
            measuredWidth = width
            revision++
            if (anchor == null && previousWidth != null && previousWidth == placedWidth) {
                anchor = capture(bottomInsetPx)?.takeUnless { it.following || it.paragraph == null }
            }
        }
        bottomInsetPx = nextBottomInsetPx
    }

    fun onPlaced(width: Int): Long? {
        if (width != measuredWidth) return null
        placedWidth = width
        if (placedRevision == revision) return null
        placedRevision = revision
        return revision
    }

    fun anchorFor(request: Long): ReadingAnchor? =
        anchor.takeIf { request == revision && request == placedRevision }

    fun finish(request: Long) {
        if (request == revision) clear()
    }

    fun clear() {
        anchor = null
    }
}

internal fun canRestoreStreamWidthChange(
    away: Boolean,
    atBottom: Boolean,
    scrolling: Boolean,
    navigationPending: Boolean,
): Boolean = away && !atBottom && !scrolling && !navigationPending

internal class StreamViewportController(
    private val continuity: ChatContinuity,
    private val scope: CoroutineScope,
    private val content: State<Pair<List<PocketModels.TurnNode>, Boolean>>,
    private val input: State<StreamViewportInput>,
    val processUiState: TurnProcessUiState,
    private val memory: StreamViewportMemory,
    val renderer: PlatformRenderer,
    private val scrollProbe: PerformanceScreenProbe,
    private val processProbe: PerformanceScreenProbe,
    val paneId: String = "main",
) {
    val listState = LazyListState()
    val markers = ParagraphMarkers()
    private val navigation = StreamViewportNavigation()
    private val widthReflow = StreamWidthReflow()
    private val prewarmCoordinator = StreamPrewarmCoordinator(scope)
    private var prewarmJumpTargetIndex by mutableStateOf<Int?>(null)
    private var prewarmJumpHintNonce by mutableLongStateOf(0L)
    private var lastObservedFirstIndex = 0
    private var lastObservedFirstOffset = 0
    private var lastScrollDirection = StreamScrollDirection.IDLE
    private var widthSettleJob: Job? = null
    private var restoringWidth: Long? = null
    private var scrollJob: Job? = null
    private var movingList: Long? = null
    private var highlightJob: Job? = null
    private var activeOutline: StreamOutlineRequest? = null
    private val saved = continuity.reading
    private var pendingReading = saved?.takeUnless { it.following }
    private val liveTurns get() = content.value.first
    private var previousTail = liveTurns.lastOrNull()?.id
    private var userScrolling = false
    private var activeDrag: DragInteraction.Start? = null
    private val dragging get() = activeDrag != null
    private var scrollStartIndex = 0
    private var scrollStartOffset = 0
    private var userScrollPending = false
    private var userScrollMeasured = false
    private var userScrollAcceptedPosition: Pair<Int, Int>? = null
    private var userScrollDrawReady = false
    private var processChange: Pair<String, Boolean>? = null
    private var frozen by mutableStateOf<HeldStreamWindow?>(null)
    var away by mutableStateOf(pendingReading != null)
        private set
    var suppressBottomPill by mutableStateOf(false)
        private set
    var lastProcessExpandMainId by mutableStateOf<String?>(null)
        private set
    var lastProcessExpandAtMs by mutableLongStateOf(0L)
        private set
    var lastProcessToggleAtMs by mutableLongStateOf(0L)
        private set
    private var jumpHighlightId by mutableStateOf<String?>(null)
    val highlightedId: String?
        get() {
            val match = continuity.chatSearchMatchId.value
            val foldedSearchHost = if (processPolicy == StreamPolicy.Process.DETAIL && match != null &&
                continuity.showChatSearchBar.value && continuity.chatSearchQuery.value.isNotBlank()
            ) {
                projection.visibleAnchorId(match, expanded).takeIf { it != match }
            } else null
            return foldedSearchHost ?: jumpHighlightId
        }

    val processPolicy: StreamPolicy.Process get() = input.value.process
    private val frame by derivedStateOf {
        val (turns, active) = content.value
        val held = frozen
        SemanticStreamEngine.frame(turns, held?.turns, away, active, renderer, frozenActive = held?.active ?: active)
    }
    private val liveProjection get() = frame.live
    val projection: TurnStreamProjection get() = frame.displayed
    val hiddenUpdates: Boolean get() = frame.hiddenUpdates
    private val expanded by derivedStateOf { expandedFor(projection) }
    val rows by derivedStateOf { projection.visibleTurns(expanded).asReversed() }
    private var renderedRows by mutableStateOf(emptyList<PocketModels.TurnNode>())
    private var presentation: Pair<String?, Boolean>? = null
    val expandedSpans by derivedStateOf {
        if (processPolicy == StreamPolicy.Process.DETAIL) emptyList()
        else projection.expandedProcessSpans(rows, expanded)
    }

    fun publishRows(rows: List<PocketModels.TurnNode>, packDigest: String?, pureReading: Boolean) {
        val nextPresentation = packDigest to pureReading
        val presentationChanged = presentation != nextPresentation
        val previousId = renderedRows.getOrNull(listState.firstVisibleItemIndex)?.id
        val anchorFolded = previousId != null && projection.visibleAnchorId(previousId, expanded) != previousId
        if ((presentationChanged || anchorFolded) && pendingReading == null && away &&
            !userScrolling && scrollJob?.isActive != true
        ) {
            pendingReading = captureReading()?.takeUnless { it.following }?.let { anchor ->
                val host = projection.visibleAnchorId(anchor.messageId, expanded)
                if (presentationChanged || host == anchor.messageId) anchor
                else anchor.copy(messageId = host, paragraph = null, messageOffset = 0)
            }
        }
        presentation = nextPresentation
        renderedRows = rows
        memory.processFrame = frame
        processUiState.publishViewport(processPolicy, liveProjection.foldableMainIds + projection.foldableMainIds)
        if (presentationChanged || anchorFolded) restore()
    }

    fun isProcessExpanded(id: String): Boolean = id in expanded

    fun topBanner(id: String): ExpandedProcessTopBanner? =
        if (processPolicy == StreamPolicy.Process.DETAIL) null else projection.expandedTopBanner(id, expanded)

    fun gapBefore(spacing: StreamViewportSpacing, node: PocketModels.TurnNode, older: PocketModels.TurnNode?): Int {
        val hierarchy = projection.hierarchy
        val owner = hierarchy.ownerOf(node.id) ?: node.id
        val olderOwner = older?.let { hierarchy.ownerOf(it.id) ?: it.id }
        return spacing.gapBefore(owner, olderOwner)
    }

    fun loadOlder() {
        val current = input.value
        if (current.hasOlder && !current.loading) current.loadOlder()
    }

    fun captureReading(): ReadingAnchor? =
        pendingReading ?: widthReflow.anchor ?: measuredReading(input.value.bottomInsetPx)

    private fun measuredReading(bottomInsetPx: Float): ReadingAnchor? {
        val index = listState.firstVisibleItemIndex
        val row = renderedRows.getOrNull(index) ?: return null
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        val turn = if (item == null || item.key == row.streamRowKey()) row
            else renderedRows.firstOrNull { it.streamRowKey() == item.key } ?: return null
        val edge = markers.edge() - bottomInsetPx
        val nearest = markers.positions(turn.id).filterValues { it <= edge }.maxByOrNull { it.value }
        return ReadingAnchor(
            turn.id, renderedRows.map { it.id }, nearest?.key,
            nearest?.let { (edge - it.value).toInt() } ?: 0,
            listState.firstVisibleItemScrollOffset, !away
        )
    }

    fun beforeWidthMeasure(width: Int, bottomInsetPx: Float) {
        widthReflow.beforeMeasure(width, bottomInsetPx) { previousInset ->
            Snapshot.withoutReadObservation {
                if (canRestoreWidth() && markers.viewport?.isAttached == true) measuredReading(previousInset)
                else null
            }
        }
    }

    fun onWidthPlaced(width: Int) {
        val widthRequest = widthReflow.onPlaced(width) ?: return
        widthSettleJob?.cancel()
        if (restoringWidth != null) cancelScroll(keepWidthReflow = true)
        if (widthReflow.anchorFor(widthRequest) == null) return
        widthSettleJob = scope.launch {
            delay(STREAM_WIDTH_SETTLE_MS)
            val anchor = widthReflow.anchorFor(widthRequest) ?: return@launch
            if (!canRestoreWidth()) {
                widthReflow.finish(widthRequest)
                return@launch
            }
            startScroll(widthRequest = widthRequest) { request ->
                try {
                    val currentRows = awaitRenderedRows() ?: return@startScroll
                    val index = currentRows.indexOfFirst { it.id == anchor.messageId }
                    if (index >= 0) moveList(request) {
                        restoreChatReadingPosition(anchor, anchor.messageId, index, listState, markers) {
                            input.value.bottomInsetPx
                        }
                    }
                } finally {
                    widthReflow.finish(widthRequest)
                }
            }
        }
    }

    private fun canRestoreWidth() = canRestoreStreamWidthChange(
        away = away,
        atBottom = atBottom(),
        scrolling = userScrolling || dragging || listState.isScrollInProgress,
        navigationPending = pendingReading != null || scrollJob?.isActive == true
    )

    fun isVisible(id: String): Boolean =
        listState.layoutInfo.visibleItemsInfo.any { item ->
            renderedRows.getOrNull(item.index)?.let { it.id == id && item.key == it.streamRowKey() } == true
        }

    fun restore() {
        val anchor = pendingReading ?: return
        if (scrollJob?.isActive == true) return
        startScroll(keepReading = true) { request -> restoreReading(request, anchor) }
    }

    private suspend fun restoreReading(request: Long, anchor: ReadingAnchor) {
        snapshotFlow { renderedRows.isNotEmpty() || (input.value.hasOlder && !input.value.loading) }.first { it }
        val found = ensureLoaded(anchor.messageId)
        if (!navigation.isCurrent(request)) return
        freeze()
        if (found) expandForTarget(anchor.messageId)
        val currentRows = awaitRenderedRows() ?: return
        val ids = currentRows.map { it.id }
        val host = projection.visibleAnchorId(anchor.messageId, expanded)
        val resolved = if (host == anchor.messageId) anchor
            else anchor.copy(messageId = host, paragraph = null, messageOffset = 0)
        val index = resolved.resolveMessage(ids)
        if (found && resolved.messageId !in ids) return
        moveList(request) {
            restoreChatReadingPosition(resolved, ids[index], index, listState, markers) { input.value.bottomInsetPx }
        }
        pendingReading = null
    }

    fun onOutline(sessionId: String, openNonce: Long, nonce: Long, id: String?) {
        if (nonce == 0L) memory.handledOutline = null
        if (id.isNullOrBlank() && activeOutline != null) {
            cancelScroll()
            restore()
        }
        if (nonce <= 0L || id.isNullOrBlank()) return
        val request = StreamOutlineRequest(sessionId, openNonce, nonce, id)
        if (memory.handledOutline != request) jump(id, outline = request)
    }

    fun quote(sourceId: String, snippet: String) {
        val target = QuoteJumpResolver.resolveQuotedTurnId(liveTurns, sourceId, snippet)
        if (target != null) jump(target) else input.value.quoteUnavailable()
    }

    fun jumpPrevious(index: Int) {
        renderedRows.getOrNull(index)?.id?.let { jump(it, highlight = false, keepWindow = true) }
    }

    fun jumpFromDetail(id: String) {
        if (!userScrolling && scrollJob?.isActive != true) jump(id)
    }

    fun prewarmJumpSignal(): Pair<Int?, Long> = prewarmJumpTargetIndex to prewarmJumpHintNonce

    fun onJumpTargetHint(rowIndex: Int) {
        if (rowIndex < 0) return
        StreamPaneFocusTracker.markInteractive(paneId)
        prewarmJumpTargetIndex = rowIndex
        prewarmJumpHintNonce++
    }

    internal fun scheduleViewportPrewarm(
        isSplitActive: Boolean,
        activeInteractivePane: String?,
        budget: StreamPrewarmBudget,
    ) {
        val currentRows = rows
        val priority = StreamPrewarmPlanner.resolvePanePrewarmPriority(
            paneId = paneId,
            isSplitActive = isSplitActive,
            activeInteractivePane = activeInteractivePane,
            prewarmEnabled = budget.enabled,
        )
        if (priority == StreamPanePrewarmPriority.DISABLED) {
            prewarmCoordinator.cancel("disabled")
            return
        }
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val lastIndex = visibleItems.lastOrNull()?.index ?: firstIndex
        val observedDirection = StreamPrewarmPlanner.resolveScrollDirection(
            previousIndex = lastObservedFirstIndex,
            previousOffset = lastObservedFirstOffset,
            currentIndex = firstIndex,
            currentOffset = firstOffset,
        )
        if (observedDirection != StreamScrollDirection.IDLE) {
            lastScrollDirection = observedDirection
            if (!scrubbing && scrollJob?.isActive != true) {
                prewarmJumpTargetIndex = null
            }
        } else if (!listState.isScrollInProgress && !dragging && !scrubbing && scrollJob?.isActive != true) {
            lastScrollDirection = StreamScrollDirection.IDLE
            prewarmJumpTargetIndex = null
        }
        lastObservedFirstIndex = firstIndex
        lastObservedFirstOffset = firstOffset

        val effectiveDebounceMs = when {
            prewarmJumpTargetIndex != null -> budget.jumpDebounceMs
            listState.isScrollInProgress || dragging -> budget.scrollDebounceMs
            else -> 0L
        }

        prewarmCoordinator.schedule(
            rows = currentRows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = paneId,
                firstVisibleIndex = firstIndex,
                lastVisibleIndex = lastIndex,
                direction = lastScrollDirection,
                jumpTargetIndex = prewarmJumpTargetIndex,
                panePriority = priority,
            ),
            budget = budget,
            debounceMs = effectiveDebounceMs,
        )
    }

    private fun jump(
        id: String,
        highlight: Boolean = true,
        keepWindow: Boolean = false,
        outline: StreamOutlineRequest? = null
    ) {
        StreamPaneFocusTracker.markInteractive(paneId)
        renderedRows.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let(::onJumpTargetHint)
        startScroll(keepReading = true, outline = outline) { request ->
            val inWindow = keepWindow && projection.contains(id)
            if (!inWindow && !ensureLoaded(id)) {
                pendingReading?.let { restoreReading(request, it) }
                return@startScroll
            }
            if (!navigation.isCurrent(request)) return@startScroll
            val source = if (inWindow) projection else liveProjection
            expandForTarget(id, source)
            val sourceExpanded = expandedFor(source)
            val destination = source.visibleAnchorId(id, sourceExpanded)
            val visibleTargetRows = source.visibleTurns(sourceExpanded)
            val atLatest = visibleTargetRows.lastOrNull()?.id == destination
            val reverseTargetIdx = visibleTargetRows.asReversed().indexOfFirst { it.id == destination }
            if (reverseTargetIdx >= 0) onJumpTargetHint(reverseTargetIdx)
            suppressBottomPill = false
            if (atLatest) follow() else freeze(refresh = !inWindow)
            val index = landOn(request, destination, animate = true, offset = ::jumpOffset)
            if (index == null) {
                pendingReading?.let { restoreReading(request, it) }
                return@startScroll
            }
            pendingReading = null
            if (highlight && navigation.isCurrent(request)) showHighlight(request, destination)
        }
    }

    fun jumpLatest() {
        if (liveTurns.isEmpty()) return
        startScroll { request ->
            follow()
            moveList(request) { scrollTo(0, 0, animate = true) }
        }
    }

    fun onSent(nonce: Long) {
        val previous = continuity.seenSendNonce
        continuity.seenSendNonce = nonce
        if (nonce > 0L && previous != nonce && (previous != null || saved == null)) jumpLatest()
    }

    fun onTailChanged() {
        val tail = liveTurns.lastOrNull()?.id
        val appended = previousTail != null && tail != previousTail
        previousTail = tail
        if (rows.isEmpty() || pendingReading != null || scrollJob?.isActive == true ||
            !SemanticStreamEngine.shouldFollow(continuity.processTurn.value != null, away,
                userScrolling || listState.isScrollInProgress)
        ) return
        startScroll { request -> moveList(request) { scrollTo(0, 0, animate = appended) } }
    }

    fun toggleProcess(mainId: String) {
        if (processPolicy == StreamPolicy.Process.DETAIL) return
        cancelScroll()
        pendingReading = null
        val nextExpanded = !isProcessExpanded(mainId)
        beginProcessChange(mainId, nextExpanded)
        val nowMs = System.currentTimeMillis()
        lastProcessToggleAtMs = nowMs
        if (nextExpanded) {
            lastProcessExpandMainId = mainId
            lastProcessExpandAtMs = nowMs
        } else if (lastProcessExpandMainId == mainId) {
            lastProcessExpandMainId = null
        }
        processUiState.setExpanded(mainId, nextExpanded, processPolicy)
    }

    fun collapse(banner: ExpandedProcessTopBanner, forceAnchor: Boolean) {
        if (!isProcessExpanded(banner.mainId) || processPolicy == StreamPolicy.Process.DETAIL) return
        beginProcessChange(banner.mainId, false)
        lastProcessToggleAtMs = System.currentTimeMillis()
        val finalBefore = renderedRows.indexOfFirst { it.id == banner.finalReplyId }
        val shouldAnchor = forceAnchor || (finalBefore >= 0 && listState.firstVisibleItemIndex > finalBefore)
        cancelScroll()
        pendingReading = null
        processUiState.setExpanded(banner.mainId, false, processPolicy)
        if (!shouldAnchor) return
        startScroll { request ->
            val index = landOn(request, banner.finalReplyId, animate = false) {
                if (it == 0) 0 else jumpOffset(it)
            } ?: return@startScroll
            val key = renderedRows[index].streamRowKey()
            val finalTop = withTimeoutOrNull(250L) {
                snapshotFlow {
                    val info = listState.layoutInfo
                    info.visibleItemsInfo.firstOrNull { it.key == key }?.let { item ->
                        (info.viewportEndOffset - info.afterContentPadding - item.offset - item.size).toFloat()
                    }
                }.filterNotNull().first()
            }
            if (finalTop != null) {
                val shift = computeFinalReplyTopAnchorDeltaPx(index, finalTop, input.value.topInsetPx)
                moveList(request) {
                    if (shift < -1f && !input.value.reduceMotion) {
                        listState.animateScrollBy(shift, tween(220, easing = FastOutSlowInEasing))
                    } else if (kotlin.math.abs(shift) > 1f) {
                        listState.scrollBy(shift)
                    }
                }
            }
            if (atBottom()) follow() else {
                suppressBottomPill = index == 0
                freeze()
            }
        }
    }

    fun onReadingShift(scrolledOffBottom: Boolean, returnedToBottom: Boolean) {
        if (scrollJob?.isActive == true || userScrolling) return
        if (scrolledOffBottom) {
            suppressBottomPill = true
            freeze()
        } else if (returnedToBottom) {
            follow()
        }
    }

    suspend fun observeDrag() {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    if (dragging) finishScrollMeasurement()
                    activeDrag = interaction
                    userScrollMeasured = false
                    beginUserScroll()
                }
                is DragInteraction.Stop -> finishDrag(interaction.start)
                is DragInteraction.Cancel -> finishDrag(interaction.start)
            }
        }
    }

    private fun finishDrag(start: DragInteraction.Start) {
        if (activeDrag !== start) return
        activeDrag = null
        finishScrollMeasurement()
        if (!listState.isScrollInProgress && !scrubbing) endUserScroll()
    }

    @Volatile
    private var scrubbing = false

    val isScrollbarScrubbing: Boolean
        get() = scrubbing

    fun onScrollbarScrubbingChange(active: Boolean) {
        if (scrubbing && !active) {
            observeUserScrollChange()
            finishScrollMeasurement()
        }
        scrubbing = active
        if (active) {
            beginUserScrollMeasurement()
            beginUserScroll()
        } else if (!dragging && !listState.isScrollInProgress && userScrolling) {
            endUserScroll()
        }
    }

    fun beginUserScrollMeasurement() {
        if (!PerformanceDiagnosticsRecorder.isCaptureEnabled() || userScrollPending || userScrollMeasured) return
        scrollStartIndex = listState.firstVisibleItemIndex
        scrollStartOffset = listState.firstVisibleItemScrollOffset
        scrollProbe.begin("chat.scroll", true)
        userScrollPending = scrollProbe.hasPending
    }

    fun onUserScrollDelta(consumed: Boolean) {
        if (!userScrollPending) return
        if (consumed) observeUserScrollChange()
        if (!dragging && !scrubbing && !listState.isScrollInProgress) {
            finishScrollMeasurement()
        }
    }

    private fun observeUserScrollChange() {
        if (!userScrollPending) return
        val index = listState.firstVisibleItemIndex
        val offset = listState.firstVisibleItemScrollOffset
        if (index == scrollStartIndex && offset == scrollStartOffset) return
        if (userScrollAcceptedPosition != null || scrollProbe.applied(true, "viewport.offset")) {
            userScrollAcceptedPosition = index to offset
        }
    }

    private fun beginProcessChange(mainId: String, open: Boolean) {
        if (!PerformanceDiagnosticsRecorder.isCaptureEnabled()) return
        val target = mainId to open
        processProbe.begin(if (open) "process.expand" else "process.collapse", target)
        processChange = target
    }

    /** Observe the scroll offset and rows that this list is about to draw. */
    fun observeViewportDraw() {
        if (scrubbing) observeUserScrollChange()
        userScrollDrawReady = userScrollAcceptedPosition?.let { (index, offset) ->
            index == listState.firstVisibleItemIndex && offset == listState.firstVisibleItemScrollOffset
        } == true
        val (mainId, targetOpen) = processChange ?: return
        val open = isProcessExpanded(mainId)
        if (open != targetOpen) return
        val layout = listState.layoutInfo
        val hasMatchingRow = layout.visibleItemsInfo.any { item ->
            val row = renderedRows.getOrNull(item.index) ?: return@any false
            if (item.key != row.streamRowKey()) return@any false
            if (open) projection.processOwnerMainId(row.id) == mainId
            else projection.hierarchy.fusedProcessEntries.containsKey(row.id) &&
                (projection.hierarchy.ownerOf(row.id) ?: row.id) == mainId
        }
        if (hasMatchingRow && layout.totalItemsCount in renderedRows.size..renderedRows.size + 1) {
            processChange = null
            processProbe.applied(mainId to open, "process.rows")
        }
    }

    fun onViewportDrawn(view: View) {
        if (userScrollDrawReady) {
            scrollProbe.drawn(view)
            userScrollDrawReady = false
            userScrollPending = false
            userScrollAcceptedPosition = null
            userScrollMeasured = listState.isScrollInProgress || dragging || scrubbing
        }
        processProbe.drawn(view)
    }

    private fun finishScrollMeasurement(unappliedOutcome: String = "no_change") {
        if (!userScrollPending) return
        scrollProbe.cancel(if (userScrollAcceptedPosition != null) "applied" else unappliedOutcome)
        userScrollPending = false
        userScrollAcceptedPosition = null
        userScrollDrawReady = false
    }

    suspend fun observeScroll() {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && movingList == null) beginUserScroll()
            else if (!scrolling && !dragging && !scrubbing) {
                if (userScrolling) endUserScroll() else finishScrollMeasurement()
            }
        }
    }

    private fun beginUserScroll() {
        StreamPaneFocusTracker.markInteractive(paneId)
        if (userScrolling) return
        userScrolling = true
        cancelScroll()
        suppressBottomPill = false
        freeze()
    }

    private fun endUserScroll() {
        userScrolling = false
        userScrollMeasured = false
        finishScrollMeasurement()
        if (atBottom()) follow() else freeze()
    }

    fun dispose() {
        prewarmCoordinator.cancel("dispose")
        StreamPaneFocusTracker.clearIfOwned(paneId)
        scrollProbe.cancel()
        processProbe.cancel()
        cancelScroll(handled = false)
    }

    private fun atBottom() =
        StreamScrollAnchor.isAtBottom(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)

    private fun follow() {
        clearWidthReflow()
        suppressBottomPill = false
        away = false
        frozen = null
    }

    private fun freeze(refresh: Boolean = false) {
        if (refresh || frozen == null) {
            val (turns, active) = content.value
            frozen = turns.takeIf { it.isNotEmpty() }?.let { HeldStreamWindow(it, active) }
        }
        away = true
    }

    private fun expandForTarget(id: String, from: TurnStreamProjection = projection) {
        val process = processPolicy
        if (process == StreamPolicy.Process.DETAIL) return
        from.processOwnerMainId(id)?.let { owner ->
            if (owner !in processUiState.expandedFor(process, from.foldableMainIds)) {
                processUiState.setExpanded(owner, true, process)
            }
        }
    }

    private fun expandedFor(source: TurnStreamProjection): Set<String> =
        source.expandedInStream(processPolicy, processUiState, input.value.pureReading)

    private suspend fun ensureLoaded(id: String): Boolean {
        if (liveProjection.contains(id)) return true
        snapshotFlow { liveProjection.contains(id) || !input.value.loading }.first { it }
        if (liveProjection.contains(id)) return true
        if (!input.value.hasOlder) return false
        val found = suspendCancellableCoroutine { response ->
            input.value.loadAnchor(id) { if (response.isActive) response.resume(it) }
        }
        return found && withTimeoutOrNull(1500L) {
            snapshotFlow { liveProjection.contains(id) }.first { it }
        } == true
    }

    private suspend fun targetIndex(request: Long, id: String): Int? = withTimeoutOrNull(450L) {
        snapshotFlow {
            if (renderedRows != rows) null
            else navigation.resolve(request, renderedRows) { it.id == id }
        }.filterNotNull().first()
    }

    private suspend fun awaitRenderedRows(): List<PocketModels.TurnNode>? = withTimeoutOrNull(450L) {
        snapshotFlow { renderedRows.takeIf { it.isNotEmpty() && it == rows } }.filterNotNull().first()
    }

    private suspend fun landOn(request: Long, id: String, animate: Boolean, offset: (Int) -> Int): Int? {
        val index = targetIndex(request, id) ?: return null
        moveList(request) { scrollTo(index, offset(index), animate) }
        // A receipt can take a slot while the list is moving.
        val settledIndex = targetIndex(request, id) ?: return null
        if (settledIndex != index) moveList(request) { scrollTo(settledIndex, offset(settledIndex), animate = false) }
        return settledIndex
    }

    private fun jumpOffset(index: Int): Int =
        ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
            index, input.value.pureReading, input.value.jumpClearancePx
        )

    private suspend fun scrollTo(index: Int, offset: Int, animate: Boolean) {
        if (animateStreamNavigation(input.value.reduceMotion, animate)) listState.animateScrollToItem(index, offset)
        else listState.scrollToItem(index, offset)
    }

    private suspend fun moveList(request: Long, block: suspend () -> Unit) {
        if (!navigation.isCurrent(request)) return
        if (!scrubbing) finishScrollMeasurement("superseded")
        movingList = request
        try {
            block()
        } finally {
            if (movingList == request) movingList = null
        }
    }

    private fun showHighlight(request: Long, id: String) {
        jumpHighlightId = id
        highlightJob = scope.launch {
            delay(1450L)
            if (navigation.isCurrent(request)) jumpHighlightId = null
        }
    }

    private fun startScroll(
        keepReading: Boolean = false,
        outline: StreamOutlineRequest? = null,
        widthRequest: Long? = null,
        block: suspend (Long) -> Unit
    ) {
        cancelScroll(keepWidthReflow = widthRequest != null)
        restoringWidth = widthRequest
        userScrolling = false
        if (!keepReading) pendingReading = null
        val request = navigation.begin()
        activeOutline = outline
        scrollJob = scope.launch {
            try {
                block(request)
                if (outline != null && navigation.isCurrent(request)) {
                    memory.handledOutline = outline
                    activeOutline = null
                }
            } finally {
                if (restoringWidth == widthRequest) restoringWidth = null
            }
        }
    }

    private fun clearWidthReflow() {
        widthSettleJob?.cancel()
        widthSettleJob = null
        widthReflow.clear()
    }

    private fun cancelScroll(handled: Boolean = true, keepWidthReflow: Boolean = false) {
        if (!keepWidthReflow) clearWidthReflow()
        restoringWidth = null
        if (handled) activeOutline?.let { memory.handledOutline = it }
        activeOutline = null
        navigation.cancel()
        scrollJob?.cancel()
        scrollJob = null
        highlightJob?.cancel()
        jumpHighlightId = null
        if (userScrolling) pendingReading = null
    }
}

@Composable
internal fun rememberStreamViewport(
    continuity: ChatContinuity,
    mapData: PocketModels.ConversationMapData,
    chatActive: Boolean,
    chatOpenNonce: Long,
    chatLoadedNonce: Long,
    justSentNonce: Long,
    jumpTargetMessageId: String?,
    jumpNonce: Long,
    pureReadingMode: Boolean,
    bottomContentPadding: Dp,
    loadingHistory: Boolean,
    hasOlder: Boolean,
    onLoadOlder: () -> Unit,
    onLoadAnchor: (String, (Boolean) -> Unit) -> Unit,
    renderer: PlatformRenderer
): StreamViewportController {
    val density = LocalDensity.current
    val context = LocalContext.current
    val policy = StreamPolicy.Native
    val content = rememberUpdatedState<Pair<List<PocketModels.TurnNode>, Boolean>>(mapData.turns to chatActive)
    val input = rememberUpdatedState(StreamViewportInput(
        policy.process, pureReadingMode, LocalReduceMotion.current,
        with(density) { bottomContentPadding.toPx() },
        with(density) { ReverseStreamExpandCompensation.OUTLINE_JUMP_CLEARANCE_DP.dp.roundToPx() },
        with(density) { StickyProcessDefaults.TOP_LANDING_INSET_DP.dp.toPx() },
        loadingHistory, hasOlder, onLoadOlder, onLoadAnchor
    ) {
        Toast.makeText(context, context.getString(R.string.chat_quote_target_not_loaded), Toast.LENGTH_SHORT).show()
    })
    val scope = rememberCoroutineScope()
    val processState = rememberTurnProcessUiState(continuity)
    val memory = rememberStreamViewportMemory(continuity)
    val padBridge = LocalPadWorkbenchBridge.current
    val pane = chatPerformancePane(padBridge)
    val isSplitActive = padBridge?.isSplitActive == true
    val perfProfile = LocalPocketPerformanceProfile.current
    val streamPrewarmBudget = perfProfile.streamPrewarm
    val scrollProbe = rememberPerformanceScreenProbe(pane, continuity)
    val processProbe = rememberPerformanceScreenProbe(pane, continuity)
    val viewport = remember(continuity, mapData.sessionId, chatOpenNonce, renderer, scrollProbe, processProbe, pane) {
        StreamViewportController(continuity, scope, content, input, processState, memory, renderer, scrollProbe, processProbe, pane)
    }
    DisposableEffect(continuity, viewport) {
        val capture: () -> ReadingAnchor? = viewport::captureReading
        continuity.captureReading = capture
        onDispose {
            if (continuity.captureReading === capture) continuity.captureReading = null
            viewport.dispose()
        }
    }
    val renderedRows = viewport.rows
    SideEffect { viewport.publishRows(renderedRows, null, pureReadingMode) }
    LaunchedEffect(viewport) { viewport.observeDrag() }
    LaunchedEffect(viewport) { viewport.observeScroll() }
    LaunchedEffect(viewport, jumpNonce, jumpTargetMessageId) {
        viewport.onOutline(mapData.sessionId, chatOpenNonce, jumpNonce, jumpTargetMessageId)
    }
    LaunchedEffect(viewport, justSentNonce) { viewport.onSent(justSentNonce) }
    LaunchedEffect(viewport, chatLoadedNonce, mapData.turns.lastOrNull()?.id) { viewport.onTailChanged() }
    RestoreChatProcessOrigin(continuity, viewport::isVisible, viewport::jumpFromDetail)
    val activeInteractivePane by StreamPaneFocusTracker.activeInteractivePane.collectAsState()
    LaunchedEffect(viewport, isSplitActive, streamPrewarmBudget) {
        if (!streamPrewarmBudget.enabled) {
            viewport.scheduleViewportPrewarm(
                isSplitActive = isSplitActive,
                activeInteractivePane = activeInteractivePane,
                budget = streamPrewarmBudget,
            )
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = viewport.listState.layoutInfo
            listOf(
                viewport.listState.firstVisibleItemIndex,
                viewport.listState.firstVisibleItemScrollOffset / 128,
                layout.visibleItemsInfo.lastOrNull()?.index ?: -1,
                viewport.rows.size,
                viewport.rows.firstOrNull()?.id,
                StreamPaneFocusTracker.activeInteractivePane.value,
                viewport.prewarmJumpSignal(),
            )
        }.collect {
            viewport.scheduleViewportPrewarm(
                isSplitActive = isSplitActive,
                activeInteractivePane = StreamPaneFocusTracker.activeInteractivePane.value,
                budget = streamPrewarmBudget,
            )
        }
    }
    return viewport
}

/** Restore the message origin if it scrolled out of view behind the turn process reader. */
@Composable
internal fun RestoreChatProcessOrigin(
    continuity: ChatContinuity,
    isVisible: (String) -> Boolean,
    jumpToMessage: suspend (String) -> Unit,
) {
    val processId by continuity.processTurn
    var previousProcessId by remember(continuity) { mutableStateOf(processId) }
    val currentIsVisible by rememberUpdatedState(isVisible)
    val currentJumpToMessage by rememberUpdatedState(jumpToMessage)
    LaunchedEffect(processId) {
        val origin = previousProcessId
        previousProcessId = processId
        if (processId == null && origin != null && !currentIsVisible(origin)) {
            currentJumpToMessage(origin)
        }
    }
}

internal fun chatPerformancePane(bridge: PadWorkbenchBridgeActions?): String = when {
    bridge?.paneSlot == PadPaneSlot.SECONDARY -> "secondary"
    bridge?.isLandscapePad == true -> "primary"
    else -> "main"
}

internal fun PocketModels.TurnNode.streamRowKey(): String =
    id?.takeIf { it.isNotBlank() }?.let { "message:$it" } ?: "unidentified:$turnIndex:$role:$createdAt"
