package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun silentRunSummaryIsReplacedByTheNextTriggerWithoutCarryingOldText() {
        val receipt = JSONObject().put("triggeredAt", "2026-12-14T02:05:03Z")
            .put("finishedAt", "2026-12-14T02:08:17Z").put("silent", true).put("summary", "report ready")
        val task = row("weekly").put("lastRun", receipt)
        val initial = SessionScheduledTasks.read(sid, data(task), null)!!
        val run = initial.tasks.single().lastRun!!
        assertEquals("report ready", run.summary)
        assertTrue(run.silent)
        assertEquals(194L, run.finishedAt!! - run.triggeredAt)
        receipt.put("triggeredAt", "2026-12-21T02:05:03Z")
        val next = SessionScheduledTasks.read(sid, data(task), initial)!!.tasks.single().lastRun!!
        assertNull(next.summary)
        assertNull(next.finishedAt)
        assertNull(SessionScheduledTasks.read(sid, data(row("weekly")), initial)!!.tasks.single().lastRun)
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

    @Test fun scheduleCountSummaryHandlesEmptyAllActiveMixedAllPausedAndUnconfirmedStates() {
        val empty = ScheduleCountSummary.fromSnapshot(null)
        assertEquals(ScheduleCountSummary.EMPTY, empty)
        assertEquals(0, empty.active)
        assertEquals(0, empty.paused)
        assertEquals(0, empty.total)
        assertFalse(empty.hasAny)
        assertFalse(empty.hasActive)
        assertFalse(empty.hasInactive)
        assertFalse(empty.allActive)
        assertFalse(empty.allPaused)
        assertEquals("", empty.compactBadgeText())
        assertEquals(emptyList<Int>(), empty.formatArgs())
        assertEquals(ScheduleCountSummary.EMPTY, ScheduleCountSummary.fromTasks(emptyList()))
        assertEquals(ScheduleCountSummary.EMPTY, ScheduleCountSummary.fromPlatformSchedules(emptyList()))

        val allActive = SessionScheduledTasks.read(sid, data(row("weekly-review", "active"), row("frame-audit", "ACTIVE")), null)!!
        assertEquals(ScheduleCountSummary(active = 2, paused = 0, total = 2), allActive.countSummary)
        assertTrue(allActive.countSummary.hasAny)
        assertTrue(allActive.countSummary.hasActive)
        assertFalse(allActive.countSummary.hasInactive)
        assertTrue(allActive.countSummary.allActive)
        assertFalse(allActive.countSummary.allPaused)
        assertEquals("2", allActive.countSummary.compactBadgeText())
        assertEquals(listOf(2), allActive.countSummary.formatArgs())
        assertEquals(R.string.session_tasks_header_active_only, allActive.countSummary.headerBadgeLabelRes())
        assertEquals(R.string.session_tasks_top_badge_desc, allActive.countSummary.topBadgeDescriptionRes())
        assertEquals(R.string.session_tasks_edge_arc_pill, allActive.countSummary.edgeArcPillLabelRes())
        assertEquals(R.string.session_tasks_handle_suffix, allActive.countSummary.handleSuffixRes())

        // ISS-370 field case: 1 active + 1 paused retains both rows while clearly reporting 1/2
        val mixed = SessionScheduledTasks.read(
            sid,
            data(
                JSONObject().put("id", "weekly-errors").put("name", "脚本错误周回顾").put("state", "active"),
                JSONObject().put("id", "iss293-frame").put("name", "ISS-293 首帧验收").put("state", "paused")
            ),
            allActive
        )!!
        assertEquals(2, mixed.tasks.size)
        assertEquals(ScheduleCountSummary(active = 1, paused = 1, total = 2), mixed.countSummary)
        assertTrue(mixed.countSummary.hasAny)
        assertTrue(mixed.countSummary.hasActive)
        assertTrue(mixed.countSummary.hasInactive)
        assertFalse(mixed.countSummary.allActive)
        assertFalse(mixed.countSummary.allPaused)
        assertEquals("1/2", mixed.countSummary.compactBadgeText())
        assertEquals(listOf(1, 2), mixed.countSummary.formatArgs())
        assertEquals(R.string.session_tasks_header_active_of_total, mixed.countSummary.headerBadgeLabelRes())
        assertEquals(R.string.session_tasks_top_badge_desc_partial, mixed.countSummary.topBadgeDescriptionRes())
        assertEquals(R.string.session_tasks_edge_arc_pill_partial, mixed.countSummary.edgeArcPillLabelRes())
        assertEquals(R.string.session_tasks_handle_suffix_partial, mixed.countSummary.handleSuffixRes())

        val allPaused = SessionScheduledTasks.read(
            sid,
            data(row("weekly-errors", "paused"), row("iss293-frame", "PAUSED")),
            mixed
        )!!
        assertEquals(2, allPaused.tasks.size)
        assertEquals(ScheduleCountSummary(active = 0, paused = 2, total = 2), allPaused.countSummary)
        assertTrue(allPaused.countSummary.hasAny)
        assertFalse(allPaused.countSummary.hasActive)
        assertTrue(allPaused.countSummary.hasInactive)
        assertFalse(allPaused.countSummary.allActive)
        assertTrue(allPaused.countSummary.allPaused)
        assertEquals("0/2", allPaused.countSummary.compactBadgeText())
        assertEquals(listOf(0, 2), allPaused.countSummary.formatArgs())
        assertEquals(R.string.session_tasks_header_active_of_total, allPaused.countSummary.headerBadgeLabelRes())

        val unconfirmed = SessionScheduledTasks.read(sid, data(row("a", "recorded"), row("b", "unknown")), null)!!
        assertEquals(ScheduleCountSummary(active = 0, paused = 0, total = 2), unconfirmed.countSummary)
        assertTrue(unconfirmed.countSummary.hasInactive)
        assertFalse(unconfirmed.countSummary.hasActive)
        assertFalse(unconfirmed.countSummary.allPaused)
        assertEquals("0/2", unconfirmed.countSummary.compactBadgeText())
    }

    @Test fun pauseAndResumeTransitionsKeepListItemStatesAndBadgeSummaryConsistent() {
        val bothActive = SessionScheduledTasks.read(sid, data(row("a", "active"), row("b", "active")), null)!!
        assertEquals(2, bothActive.tasks.count { it.isActive })
        assertEquals(bothActive.tasks.count { it.isActive }, bothActive.countSummary.active)
        assertEquals(bothActive.tasks.size, bothActive.countSummary.total)
        assertEquals("2", bothActive.countSummary.compactBadgeText())

        // Pause rule "b": list still keeps both "a" and "b"; header & item state agree on 1/2
        val onePaused = SessionScheduledTasks.read(sid, data(row("a", "active"), row("b", "paused")), bothActive)!!
        assertEquals(listOf("a", "b"), onePaused.tasks.map { it.id })
        assertTrue(onePaused.tasks[0].isActive)
        assertFalse(onePaused.tasks[0].isPaused)
        assertEquals(R.string.session_task_active, ScheduleCountSummary.stateLabelRes(onePaused.tasks[0].state))
        assertFalse(onePaused.tasks[1].isActive)
        assertTrue(onePaused.tasks[1].isPaused)
        assertEquals(R.string.session_task_paused, ScheduleCountSummary.stateLabelRes(onePaused.tasks[1].state))
        assertEquals(onePaused.tasks.count { it.isActive }, onePaused.countSummary.active)
        assertEquals(onePaused.tasks.count { it.isPaused }, onePaused.countSummary.paused)
        assertEquals(onePaused.tasks.size, onePaused.countSummary.total)
        assertEquals("1/2", onePaused.countSummary.compactBadgeText())

        // Pause rule "a" too: 0/2 active, both still listed as paused
        val bothPaused = SessionScheduledTasks.read(sid, data(row("a", "paused"), row("b", "paused")), onePaused)!!
        assertEquals(listOf("a", "b"), bothPaused.tasks.map { it.id })
        assertTrue(bothPaused.tasks.all { it.isPaused && !it.isActive })
        assertEquals(0, bothPaused.countSummary.active)
        assertEquals(2, bothPaused.countSummary.paused)
        assertEquals(2, bothPaused.countSummary.total)
        assertEquals("0/2", bothPaused.countSummary.compactBadgeText())

        // Resume rule "b": back to 1/2 active
        val resumedOne = SessionScheduledTasks.read(sid, data(row("a", "paused"), row("b", "active")), bothPaused)!!
        assertEquals(resumedOne.tasks.count { it.isActive }, resumedOne.countSummary.active)
        assertEquals("1/2", resumedOne.countSummary.compactBadgeText())

        // Resume rule "a": back to all active ("2")
        val resumedAll = SessionScheduledTasks.read(sid, data(row("a", "active"), row("b", "active")), resumedOne)!!
        assertEquals(resumedAll.tasks.count { it.isActive }, resumedAll.countSummary.active)
        assertEquals("2", resumedAll.countSummary.compactBadgeText())
        assertEquals(R.string.session_tasks_header_active_only, resumedAll.countSummary.headerBadgeLabelRes())

        // Platform schedules share the exact same count helper when toggling paused/active status
        val activeSchedules = listOf(
            WorkbenchModels.PlatformScheduleItem("s1", "codex", "schedule", "Weekly", "Mon 09:00", null, "active"),
            WorkbenchModels.PlatformScheduleItem("s2", "lumi", "wakeup", "Audit", "Fri 10:00", null, "active")
        )
        assertEquals("2", ScheduleCountSummary.fromPlatformSchedules(activeSchedules).compactBadgeText())
        val pausedOneSchedule = activeSchedules.map { if (it.id == "s2") it.copy(status = "paused") else it }
        val platformMixed = ScheduleCountSummary.fromPlatformSchedules(pausedOneSchedule)
        assertEquals(2, pausedOneSchedule.size)
        assertEquals(ScheduleCountSummary(active = 1, paused = 1, total = 2), platformMixed)
        assertEquals("1/2", platformMixed.compactBadgeText())
        assertEquals(R.string.session_tasks_header_active_of_total, platformMixed.headerBadgeLabelRes())
    }
}
