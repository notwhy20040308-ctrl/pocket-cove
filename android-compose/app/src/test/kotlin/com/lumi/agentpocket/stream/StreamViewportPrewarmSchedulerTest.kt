package com.lumi.agentpocket

import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class StreamViewportPrewarmSchedulerTest {
    private fun markdownRows(count: Int): List<PocketModels.TurnNode> {
        val raw = (0 until count).map { i ->
            JSONObject()
                .put("id", "m$i")
                .put("role", "assistant")
                .put("status", "final")
                .put("text", "## Heading $i\n\n| Col | Val |\n| --- | --- |\n| k | $i |")
                .put("createdAt", "2026-12-05T14:00:${(i % 60).toString().padStart(2, '0')}Z")
        }
        // reverseLayout order: index 0 is newest ("m{count-1}"), index last is oldest ("m0")
        return PocketModels.buildMapFromMessages("prewarm:test", raw).turns.asReversed()
    }

    @Test
    fun selectsDirectionalLookaheadForUpwardAndDownwardScrolling() {
        val rows = markdownRows(40)

        val upward = StreamPrewarmPlanner.selectCandidates(
            rows = rows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = "primary",
                firstVisibleIndex = 10,
                lastVisibleIndex = 12,
                direction = StreamScrollDirection.TOWARD_OLDER,
            ),
        )
        assertTrue(upward.isNotEmpty())
        assertEquals(13, upward.first().rowIndex)
        assertEquals("ahead_older", upward.first().reason)
        assertTrue(upward.any { it.rowIndex == 20 })

        val downward = StreamPrewarmPlanner.selectCandidates(
            rows = rows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = "primary",
                firstVisibleIndex = 20,
                lastVisibleIndex = 22,
                direction = StreamScrollDirection.TOWARD_NEWER,
            ),
        )
        assertTrue(downward.isNotEmpty())
        assertEquals(19, downward.first().rowIndex)
        assertEquals("ahead_newer", downward.first().reason)
        assertTrue(downward.any { it.rowIndex == 12 })
    }

    @Test
    fun sharedJumpTargetPrioritizesDistantTableLandingZoneForBothScrollbarAndOutline() {
        val rows = markdownRows(60)
        val candidates = StreamPrewarmPlanner.selectCandidates(
            rows = rows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = "primary",
                firstVisibleIndex = 0,
                lastVisibleIndex = 3,
                direction = StreamScrollDirection.IDLE,
                jumpTargetIndex = 48,
            ),
        )
        assertEquals(48, candidates.first().rowIndex)
        assertEquals("jump_target", candidates.first().reason)
        assertTrue(candidates.map { it.rowIndex }.containsAll(listOf(48, 49, 47, 50, 46)))
        assertFalse(candidates.any { it.rowIndex < 40 })
    }

    @Test
    fun dualPanePrioritizesInteractivePaneAndLimitsBackgroundSplitBudget() {
        val rows = markdownRows(30)
        val interactivePriority = StreamPrewarmPlanner.resolvePanePrewarmPriority(
            paneId = "primary",
            isSplitActive = true,
            activeInteractivePane = "primary",
            prewarmEnabled = true,
        )
        val backgroundPriority = StreamPrewarmPlanner.resolvePanePrewarmPriority(
            paneId = "secondary",
            isSplitActive = true,
            activeInteractivePane = "primary",
            prewarmEnabled = true,
        )
        assertEquals(StreamPanePrewarmPriority.INTERACTIVE, interactivePriority)
        assertEquals(StreamPanePrewarmPriority.BACKGROUND_SPLIT, backgroundPriority)

        val bgCandidates = StreamPrewarmPlanner.selectCandidates(
            rows = rows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = "secondary",
                firstVisibleIndex = 0,
                lastVisibleIndex = 4,
                direction = StreamScrollDirection.TOWARD_OLDER,
                panePriority = backgroundPriority,
            ),
        )
        assertTrue(bgCandidates.size <= 2)

        val disabledCandidates = StreamPrewarmPlanner.selectCandidates(
            rows = rows,
            snapshot = StreamPrewarmViewportSnapshot(
                paneId = "primary",
                firstVisibleIndex = 0,
                lastVisibleIndex = 4,
                direction = StreamScrollDirection.TOWARD_OLDER,
                panePriority = StreamPrewarmPlanner.resolvePanePrewarmPriority(
                    paneId = "primary",
                    isSplitActive = false,
                    activeInteractivePane = "primary",
                    prewarmEnabled = false,
                ),
            ),
        )
        assertTrue(disabledCandidates.isEmpty())
    }

    @Test
    fun coordinatorCancelsStaleDirectionBatchWhenDirectionReversesOrJumpChanges() {
        val rows = markdownRows(40)
        val dispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        val warmed = CopyOnWriteArrayList<String>()
        val gate = CompletableDeferred<Unit>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        try {
            val coordinator = StreamPrewarmCoordinator(
                scope = scope,
                dispatcher = kotlinx.coroutines.Dispatchers.Default,
                isAlreadyWarmed = { false },
                warmNode = { node ->
                    warmed.add(node.id)
                    if (warmed.size == 1) {
                        // Hold briefly so reversal cancels the in-flight batch deterministically.
                        Thread.sleep(60L)
                    }
                },
            )
            coordinator.schedule(
                rows = rows,
                snapshot = StreamPrewarmViewportSnapshot(
                    paneId = "primary",
                    firstVisibleIndex = 10,
                    lastVisibleIndex = 12,
                    direction = StreamScrollDirection.TOWARD_OLDER,
                ),
            )
            // Immediately reverse direction before batch 1 completes.
            coordinator.schedule(
                rows = rows,
                snapshot = StreamPrewarmViewportSnapshot(
                    paneId = "primary",
                    firstVisibleIndex = 12,
                    lastVisibleIndex = 14,
                    direction = StreamScrollDirection.TOWARD_NEWER,
                ),
            )
            assertTrue(coordinator.cancelledBatches.get() >= 1)
            assertEquals(2, coordinator.scheduledBatches.get())
            coordinator.cancel("test_cleanup")
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
        assertEquals(
            StreamScrollDirection.TOWARD_OLDER,
            StreamPrewarmPlanner.resolveScrollDirection(5, 0, 6, 0),
        )
        assertEquals(
            StreamScrollDirection.TOWARD_NEWER,
            StreamPrewarmPlanner.resolveScrollDirection(6, 0, 5, 0),
        )
    }
}
