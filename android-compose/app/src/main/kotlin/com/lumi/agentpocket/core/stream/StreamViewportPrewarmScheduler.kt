package com.lumi.agentpocket

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
private val SingleLanePrewarmDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

internal enum class StreamScrollDirection {
    TOWARD_OLDER,
    TOWARD_NEWER,
    IDLE,
}

internal enum class StreamPanePrewarmPriority {
    INTERACTIVE,
    BACKGROUND_SPLIT,
    DISABLED,
}

internal data class StreamPrewarmViewportSnapshot(
    val paneId: String,
    val firstVisibleIndex: Int,
    val lastVisibleIndex: Int,
    val direction: StreamScrollDirection,
    val jumpTargetIndex: Int? = null,
    val panePriority: StreamPanePrewarmPriority = StreamPanePrewarmPriority.INTERACTIVE,
)

internal data class StreamPrewarmCandidate(
    val rowIndex: Int,
    val node: PocketModels.TurnNode,
    val reason: String,
)

/**
 * Tracks which split pane is currently interactive (scrolled, scrubbed, jumped, or focused)
 * so dual-pane prewarming prioritizes the interactive pane without starving live streaming
 * on the other pane.
 */
internal object StreamPaneFocusTracker {
    val activeInteractivePane = MutableStateFlow<String?>(null)

    fun markInteractive(paneId: String) {
        if (paneId.isNotBlank() && activeInteractivePane.value != paneId) {
            activeInteractivePane.value = paneId
        }
    }

    fun clearIfOwned(paneId: String) {
        if (activeInteractivePane.value == paneId) {
            activeInteractivePane.value = null
        }
    }
}

internal fun isDefaultPrewarmCandidate(node: PocketModels.TurnNode): Boolean {
    if (node.status == "streaming") return false
    val text = node.fullText.orEmpty()
    return text.isNotBlank() && hasMarkdownSyntax(text)
}

internal object StreamPrewarmPlanner {
    private const val INTERACTIVE_MAX_CANDIDATES = 12
    private const val INTERACTIVE_AHEAD_ROWS = 8
    private const val INTERACTIVE_BEHIND_ROWS = 2
    private const val IDLE_OLDER_AHEAD_ROWS = 6
    private const val IDLE_NEWER_AHEAD_ROWS = 2
    private const val JUMP_HALO_MAX_CANDIDATES = 8
    private const val JUMP_HALO_RADIUS = 5
    private const val BACKGROUND_SPLIT_MAX_CANDIDATES = 2

    /**
     * Computes scroll direction for `reverseLayout = true` chat lists
     * (index `0` = newest message at bottom, increasing index = older history upward).
     */
    fun resolveScrollDirection(
        previousIndex: Int,
        previousOffset: Int,
        currentIndex: Int,
        currentOffset: Int,
    ): StreamScrollDirection = when {
        currentIndex > previousIndex -> StreamScrollDirection.TOWARD_OLDER
        currentIndex < previousIndex -> StreamScrollDirection.TOWARD_NEWER
        currentOffset > previousOffset -> StreamScrollDirection.TOWARD_OLDER
        currentOffset < previousOffset -> StreamScrollDirection.TOWARD_NEWER
        else -> StreamScrollDirection.IDLE
    }

    fun resolvePanePrewarmPriority(
        paneId: String,
        isSplitActive: Boolean,
        activeInteractivePane: String?,
        prewarmEnabled: Boolean,
    ): StreamPanePrewarmPriority {
        if (!prewarmEnabled) return StreamPanePrewarmPriority.DISABLED
        if (!isSplitActive) return StreamPanePrewarmPriority.INTERACTIVE
        return if (activeInteractivePane == null || activeInteractivePane == paneId) {
            StreamPanePrewarmPriority.INTERACTIVE
        } else {
            StreamPanePrewarmPriority.BACKGROUND_SPLIT
        }
    }

    /**
     * Selects a bounded, priority-ordered list of Markdown bubbles to prewarm in `rows`
     * (newest-first `reverseLayout` order) based on pane priority, visible window, scroll
     * direction, and shared jump target (scrollbar scrub or outline/quote jump).
     */
    fun selectCandidates(
        rows: List<PocketModels.TurnNode>,
        snapshot: StreamPrewarmViewportSnapshot,
        isEligible: (PocketModels.TurnNode) -> Boolean = ::isDefaultPrewarmCandidate,
        budget: StreamPrewarmBudget? = null,
    ): List<StreamPrewarmCandidate> {
        if (rows.isEmpty() || snapshot.panePriority == StreamPanePrewarmPriority.DISABLED || budget?.enabled == false) {
            return emptyList()
        }
        val maxCandidates = budget?.interactiveMaxCandidates ?: INTERACTIVE_MAX_CANDIDATES
        val aheadRows = budget?.interactiveAheadRows ?: INTERACTIVE_AHEAD_ROWS
        val behindRows = budget?.interactiveBehindRows ?: INTERACTIVE_BEHIND_ROWS
        val idleOlderRows = budget?.idleOlderAheadRows ?: IDLE_OLDER_AHEAD_ROWS
        val idleNewerRows = budget?.idleNewerAheadRows ?: IDLE_NEWER_AHEAD_ROWS
        val jumpMax = budget?.jumpHaloMaxCandidates ?: JUMP_HALO_MAX_CANDIDATES
        val jumpRadius = budget?.jumpHaloRadius ?: JUMP_HALO_RADIUS
        val bgMax = budget?.backgroundSplitMaxCandidates ?: BACKGROUND_SPLIT_MAX_CANDIDATES
        val lastIdx = rows.lastIndex
        val result = ArrayList<StreamPrewarmCandidate>()
        val seenIds = HashSet<String>()

        fun tryAdd(index: Int, reason: String, limit: Int): Boolean {
            if (result.size >= limit) return false
            if (index !in 0..lastIdx) return true
            val node = rows[index]
            val key = node.id.ifEmpty { "idx:$index" }
            if (!seenIds.add(key)) return true
            if (isEligible(node)) {
                result.add(StreamPrewarmCandidate(rowIndex = index, node = node, reason = reason))
            }
            return result.size < limit
        }

        if (snapshot.panePriority == StreamPanePrewarmPriority.BACKGROUND_SPLIT) {
            // Keep a minimal live-tail/visible budget so the secondary split pane continues
            // receiving smooth stream updates without competing with the interactive pane.
            val start = snapshot.firstVisibleIndex.coerceIn(0, lastIdx)
            val end = snapshot.lastVisibleIndex.coerceIn(start, lastIdx)
            for (idx in start..end) {
                if (!tryAdd(idx, "background_visible", bgMax)) break
            }
            if (result.size < bgMax) {
                tryAdd(0, "background_tail", bgMax)
            }
            return result
        }

        val jumpTarget = snapshot.jumpTargetIndex?.coerceIn(0, lastIdx)
        if (jumpTarget != null) {
            tryAdd(jumpTarget, "jump_target", jumpMax)
            for (delta in 1..jumpRadius) {
                if (!tryAdd(jumpTarget + delta, "jump_halo", jumpMax)) break
                if (!tryAdd(jumpTarget - delta, "jump_halo", jumpMax)) break
            }
            return result
        }

        val firstVisible = snapshot.firstVisibleIndex.coerceIn(0, lastIdx)
        val lastVisible = snapshot.lastVisibleIndex.coerceIn(firstVisible, lastIdx)

        when (snapshot.direction) {
            StreamScrollDirection.TOWARD_OLDER -> {
                for (delta in 1..aheadRows) {
                    if (!tryAdd(lastVisible + delta, "ahead_older", maxCandidates)) break
                }
                for (idx in lastVisible downTo firstVisible) {
                    if (!tryAdd(idx, "visible", maxCandidates)) break
                }
                for (delta in 1..behindRows) {
                    if (!tryAdd(firstVisible - delta, "behind_guard", maxCandidates)) break
                }
            }
            StreamScrollDirection.TOWARD_NEWER -> {
                for (delta in 1..aheadRows) {
                    if (!tryAdd(firstVisible - delta, "ahead_newer", maxCandidates)) break
                }
                for (idx in firstVisible..lastVisible) {
                    if (!tryAdd(idx, "visible", maxCandidates)) break
                }
                for (delta in 1..behindRows) {
                    if (!tryAdd(lastVisible + delta, "behind_guard", maxCandidates)) break
                }
            }
            StreamScrollDirection.IDLE -> {
                for (idx in firstVisible..lastVisible) {
                    if (!tryAdd(idx, "visible", maxCandidates)) break
                }
                for (delta in 1..idleOlderRows) {
                    if (!tryAdd(lastVisible + delta, "idle_older", maxCandidates)) break
                }
                for (delta in 1..idleNewerRows) {
                    if (!tryAdd(firstVisible - delta, "idle_newer", maxCandidates)) break
                }
            }
        }
        return result
    }
}

/**
 * Host-owned cancellable prewarm coordinator. Cancels stale-direction or superseded jump
 * work immediately when the user reverses scroll direction, scrubs/jumps to a distant anchor,
 * or switches interactive split panes.
 */
internal class StreamPrewarmCoordinator(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = SingleLanePrewarmDispatcher,
    private val isAlreadyWarmed: (PocketModels.TurnNode) -> Boolean = { node ->
        val text = node.fullText.orEmpty()
        text.length <= MARKDOWN_BLOCK_SPLIT_THRESHOLD && MarkdownAstCache.get(text) != null
    },
    private val warmNode: (PocketModels.TurnNode) -> Unit = { node ->
        val text = node.fullText.orEmpty()
        prewarmCompletedMarkdown(text) { MarkdownAstCache.getOrParseSingle(it) }
    },
) {
    private var activeJob: Job? = null
    private var activeSignature: String? = null
    private var activeDirection: StreamScrollDirection? = null
    private var activeJumpTarget: Int? = null

    val scheduledBatches = AtomicInteger(0)
    val cancelledBatches = AtomicInteger(0)
    val warmedNodes = AtomicInteger(0)
    val skippedCachedNodes = AtomicInteger(0)

    fun schedule(
        rows: List<PocketModels.TurnNode>,
        snapshot: StreamPrewarmViewportSnapshot,
        isEligible: (PocketModels.TurnNode) -> Boolean = ::isDefaultPrewarmCandidate,
        budget: StreamPrewarmBudget? = null,
        debounceMs: Long = 0L,
    ) {
        if (snapshot.panePriority == StreamPanePrewarmPriority.DISABLED || budget?.enabled == false) {
            cancel("disabled")
            return
        }
        val candidates = StreamPrewarmPlanner.selectCandidates(rows, snapshot, isEligible, budget)
        if (candidates.isEmpty()) {
            if (activeJumpTarget != snapshot.jumpTargetIndex) {
                cancel("empty_target")
            }
            return
        }
        val signature = buildString {
            append(snapshot.paneId).append('|')
            append(snapshot.panePriority.name).append('|')
            append(snapshot.direction.name).append('|')
            append(snapshot.jumpTargetIndex).append('|')
            for (c in candidates) {
                append(c.node.id).append(':').append(c.node.fullText?.length ?: 0).append(',')
            }
        }
        if (signature == activeSignature && activeJob?.isActive == true) {
            return
        }

        val directionReversed = activeDirection != null &&
            activeDirection != StreamScrollDirection.IDLE &&
            snapshot.direction != StreamScrollDirection.IDLE &&
            activeDirection != snapshot.direction
        val jumpChanged = activeJumpTarget != snapshot.jumpTargetIndex
        if (activeJob?.isActive == true && (directionReversed || jumpChanged || signature != activeSignature)) {
            activeJob?.cancel()
            cancelledBatches.incrementAndGet()
        }

        activeSignature = signature
        activeDirection = snapshot.direction
        activeJumpTarget = snapshot.jumpTargetIndex
        scheduledBatches.incrementAndGet()

        activeJob = scope.launch(dispatcher) {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            for (candidate in candidates) {
                ensureActive()
                if (isAlreadyWarmed(candidate.node)) {
                    skippedCachedNodes.incrementAndGet()
                    continue
                }
                ensureActive()
                warmNode(candidate.node)
                warmedNodes.incrementAndGet()
                yield()
            }
        }
    }

    fun cancel(reason: String = "dispose") {
        if (activeJob?.isActive == true) {
            activeJob?.cancel()
            cancelledBatches.incrementAndGet()
        }
        activeJob = null
        activeSignature = null
        activeDirection = null
        activeJumpTarget = null
    }
}
