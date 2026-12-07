package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionScheduledTasksTest {
    private val sid = "codex:home"
    private fun row(id: String, state: String = "active") =
        JSONObject().put("id", id).put("name", "Check " + id).put("state", state)

    private fun data(vararg rows: JSONObject) = JSONObject()
        .put("availability", "available").put("tasks", JSONArray(rows.toList()))

    @Test fun initialSnapshotAndStreamReplayGiveTheSameSingleCard() {
        val task = row("thread-poll")
            .put("cadence", JSONObject().put("unit", "minute").put("interval", 5))
            .put("nextRunAt", "2026-12-04T04:00:00Z")
        val status = JSONObject().put("scheduledTasks", data(task))
        val initial = SessionScheduledTasks.read(sid, status.getJSONObject("scheduledTasks"), null)!!
        val replay = SessionScheduledTasks.read(sid, data(task, task), initial)
        assertEquals(initial, replay)
        assertEquals(SessionScheduledTasks.Cadence("minute", 5), initial.tasks.single().cadence)
        assertEquals(1796356800L, initial.tasks.single().nextRunAtSec)
    }

    @Test fun pauseDeleteAndReentryAreFullReplacements() {
        val original = SessionScheduledTasks.read(sid, data(row("a"), row("b")), null)
        val paused = SessionScheduledTasks.read(sid, data(row("b", "paused")), original)
        assertEquals(listOf("b"), paused!!.tasks.map { it.id })
        assertEquals("paused", paused.tasks.single().state)
        assertEquals(paused, SessionScheduledTasks.read(sid, data(row("b", "paused")), null))
        assertTrue(SessionScheduledTasks.read(sid, data(), paused)!!.tasks.isEmpty())
    }

    @Test fun unavailableKeepsOnlySameSessionLastKnownState() {
        val recorded = SessionScheduledTasks.read(sid, data(row("a", "recorded")), null)!!
        val unavailable = JSONObject().put("availability", "unavailable")
        val cached = SessionScheduledTasks.read(sid, unavailable, recorded)!!
        assertEquals("recorded", cached.tasks.single().state)
        assertTrue(cached.stale)
        assertFalse(SessionScheduledTasks.read(sid, data(row("a")), cached)!!.stale)
        assertNull(SessionScheduledTasks.read("aistudio:other", unavailable, cached))
    }

    @Test fun bothSkinsReceiveOnlyTheirCurrentSessionAndLabelDisconnectedData() {
        val snapshot = SessionScheduledTasks.read(sid, data(row("a")), null)!!
        val session = PocketModels.SessionItem().apply { id = sid }
        val online = PocketModels.ConnectionMeta().apply { this.online = true; stale = false }
        val state = AgentPocketUiState(activeSession = session, scheduledTasks = snapshot, connMeta = online)
        for (paper in listOf(false, true)) {
            val ui = state.copy(paperJournal = paper)
            assertEquals(snapshot, ui.chatProjection().scheduledTasks)
            val disconnected = ui.copy(streamCursorNotice = StreamCursorNoticeKind.RECONNECTING)
            assertTrue(disconnected.chatProjection().scheduledTasks!!.stale)
            val other = PocketModels.SessionItem().apply { id = "another" }
            assertNull(ui.copy(activeSession = other).chatProjection().scheduledTasks)
        }
    }

    @Test fun missingOrUnsupportedReadModelHasNoCard() {
        val old = SessionScheduledTasks.read(sid, data(row("a")), null)
        assertNull(SessionScheduledTasks.read(sid, null, old))
        assertNull(SessionScheduledTasks.read(sid, JSONObject().put("availability", "unsupported"), old))
    }

    @Test fun malformedRowsSkipOnlyMissingNamesAndIds() {
        val unknown = row("a", "new-state").put("cadence", JSONObject().put("unit", "minute").put("interval", 0))
        val result = SessionScheduledTasks.read(sid, data(row(""), row("b").put("name", JSONObject.NULL), unknown), null)!!
        assertEquals("a", result.tasks.single().id)
        assertNull(result.tasks.single().cadence)
        assertNull(result.tasks.single().nextRunAtSec)
        assertEquals("new-state", result.tasks.single().state)
    }

    @Test fun edgeArcTripleTargetClassifiesGoalScheduledAndHubWithHysteresis() {
        assertEquals(
            EdgeArcDualTarget.VIEW_SCHEDULED_TASKS,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 0f, scheduledTasksAvailable = true)
        )
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(goalModeActive = false, armed = true, dyDp = -30f, scheduledTasksAvailable = true)
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(goalModeActive = true, armed = true, dyDp = 30f, scheduledTasksAvailable = true)
        )
        // Hysteresis band preserves previous outer selection
        assertEquals(
            EdgeArcDualTarget.VIEW_GOAL,
            classifyEdgeArcDualTarget(
                goalModeActive = true,
                armed = true,
                dyDp = -20f,
                previouslySelected = EdgeArcDualTarget.VIEW_GOAL,
                scheduledTasksAvailable = true
            )
        )
        assertEquals(
            EdgeArcDualTarget.OPEN_HUB,
            classifyEdgeArcDualTarget(
                goalModeActive = true,
                armed = true,
                dyDp = 20f,
                previouslySelected = EdgeArcDualTarget.OPEN_HUB,
                scheduledTasksAvailable = true
            )
        )
        // Triple pill layouts stay non-overlapping and inside safe bounds
        val (upper, middle, lower) = resolveEdgeTriplePillLayouts(
            leftSide = true,
            anchorY = 420f,
            pullProgress = 1f,
            viewportWidth = 1080f,
            safeTop = 90f,
            safeBottom = 2100f,
            density = 3f
        )
        assertTrue(upper.bottom < middle.top)
        assertTrue(middle.bottom < lower.top)
        assertTrue(upper.top >= 90f && lower.bottom <= 2100f)

        // Cool teal scheduled visual identity is distinct from Goal Mode's warm amber/vermilion
        assertNotEquals(
            resolveGoalTopBadgeVisualSpec(paper = false, night = false).iconColor,
            resolveScheduledTasksVisualSpec(paper = false, night = false).accent
        )
        assertNotEquals(
            resolveGoalTopBadgeVisualSpec(paper = true, night = false).iconColor,
            resolveScheduledTasksVisualSpec(paper = true, night = false).accent
        )
    }

}
