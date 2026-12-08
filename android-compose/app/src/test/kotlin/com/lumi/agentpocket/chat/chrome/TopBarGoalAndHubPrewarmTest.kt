package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral contract tests for top-bar model font stepping, Goal Mode receipt activation,
 * and ProjectHub pre-warm keep-alive store.
 */
class TopBarGoalAndHubPrewarmTest {

    @Test
    fun topBarSecondRowStepsModelFontWhenCrowdedAt100PctContext() {
        // 17-char "Gemini 4 Neon · 高" must step down when shield + subagents + 100% danger / active subagents appear
        val model17 = "Gemini 4 Neon · 高"
        assertEquals(17, model17.length)
        assertEquals(
            10.5f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = true,
                ctxLabelLength = "100%".length,
                activeSubagents = 1
            ),
            0.001f
        )
        assertEquals(
            10.5f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = false,
                ctxLabelLength = "62%".length,
                activeSubagents = 1
            ),
            0.001f
        )
        // Calm uncrowded row stays at 11sp
        assertEquals(
            11f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = model17,
                showPermissionShield = true,
                showSubagentBadge = false,
                ctxElevated = false,
                ctxLabelLength = "45%".length,
                activeSubagents = 0
            ),
            0.001f
        )
        // Short model name stays at 11sp even when crowded
        assertEquals(
            11f,
            ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
                modelBadge = "GPT-5 · 高",
                showPermissionShield = true,
                showSubagentBadge = true,
                ctxElevated = true,
                ctxLabelLength = "100%".length,
                activeSubagents = 2
            ),
            0.001f
        )
    }

    @Test
    fun goalModeReceiptAndSessionProgressActivateGoalModeForMatchingSessionOnly() {
        val goalIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "goal",
            body = JSONObject().put("operationId", "op-goal-1")
        )
        val compactIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "compact",
            body = JSONObject().put("operationId", "op-compact-1")
        )
        val activeGoalReceipt = SlashReceipt(goalIntent, "running", SlashReceipt.Mode.ACCEPTED, accepted = true)
        val busyGoalReceipt = SlashReceipt(goalIntent, "submitting", SlashReceipt.Mode.BUSY)
        val completedGoalReceipt = SlashReceipt(goalIntent, "done", SlashReceipt.Mode.COMPLETED)
        val compactReceipt = SlashReceipt(compactIntent, "running", SlashReceipt.Mode.ACCEPTED, accepted = true)

        assertTrue(isGoalModeActiveReceipt(activeGoalReceipt))
        assertTrue(isGoalModeActiveReceipt(busyGoalReceipt))
        assertFalse(isGoalModeActiveReceipt(completedGoalReceipt))
        assertFalse(isGoalModeActiveReceipt(compactReceipt))

        // Session Goal Mode reactivity: either active /goal receipt OR running runProgress.goal
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s1",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = listOf(listOf(activeGoalReceipt))
            )
        )
        assertFalse(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:other",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = null,
                receiptGroups = listOf(listOf(activeGoalReceipt))
            )
        )
        val runningGoalProgress = RunProgressModels.RunProgressSnapshot(
            status = "running",
            goal = RunProgressModels.RunGoal(title = "Finish release checks", mode = "long_goal")
        )
        assertTrue(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s2",
                chatStatus = "running",
                sessionStatus = "running",
                runProgress = runningGoalProgress,
                receiptGroups = emptyList()
            )
        )
        assertFalse(
            resolveGoalModeActiveForSession(
                sessionId = "antigravity:s2",
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = runningGoalProgress.copy(
                    status = "completed",
                    goal = runningGoalProgress.goal?.copy(status = "completed")
                ),
                receiptGroups = emptyList()
            )
        )
    }

    @Test
    fun projectHubKeepAliveSessionStoreResetsOnFreshOpenAndRestoresUndoVisit() {
        val store = ProjectHubKeepAliveSessionStore()

        // 1. Fresh open on Overview tab
        val visitA = store.resolveOnOpen(hubKey = "visit-a", initialTab = HubPage.Overview.tabIndex)
        assertEquals(HubPage.Overview, visitA.navStack.current)
        assertEquals("active", visitA.issueFilter)

        // 2. User drills into Issues tab & switches filter, then hands off to chat
        val drilled = visitA.copy(
            navStack = visitA.navStack.push(HubPage.Issues),
            issueFilter = "all"
        )
        store.record("visit-a", drilled)

        // 3. Subsequent fresh open on Ideas tab with new hubKey starts cleanly on Ideas
        val visitB = store.resolveOnOpen(hubKey = "visit-b", initialTab = HubPage.Ideas.tabIndex)
        assertEquals(HubPage.Ideas, visitB.navStack.current)
        assertEquals("active", visitB.issueFilter)
        assertNotEquals(drilled.navStack, visitB.navStack)

        // 4. Undo Handoff re-opens visit-a -> restores exact drilled Issues stack & filter
        val restoredA = store.resolveOnOpen(hubKey = "visit-a", initialTab = HubPage.Overview.tabIndex)
        assertEquals(drilled, restoredA)
        assertTrue(restoredA.navStack.canPop)
        assertEquals(HubPage.Issues, restoredA.navStack.current)
        assertEquals("all", restoredA.issueFilter)

        // 5. Retention cleanup prunes closed visits while keeping retained handoff visits
        store.record("visit-b", visitB)
        store.retainOnly(setOf("visit-a"))
        assertEquals(drilled, store.snapshotFor("visit-a"))
        assertNull(store.snapshotFor("visit-b"))
    }
}
