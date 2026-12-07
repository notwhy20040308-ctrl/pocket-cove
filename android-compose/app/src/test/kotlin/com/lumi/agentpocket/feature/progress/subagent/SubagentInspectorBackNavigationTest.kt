package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentInspectorBackNavigationTest {

    private fun sampleSubagent(id: String) = PocketModels.SessionItem().apply {
        this.id = id
        this.agent = "codex"
        this.displayTitle = "Euler"
        this.status = "running"
        this.updatedAt = "2026-12-08T05:36:00Z"
        this.subagentNickname = "Euler"
        this.subagentRole = "worker"
    }

    @Test
    fun `back press from single subagent detail returns to subagent list without dismissing`() {
        val child = sampleSubagent("codex:euler-1")
        val state = SubagentInspectorState(
            initialItems = listOf(child),
            initialHydrated = true,
            initialObservedCounts = 1 to 1,
        )
        state.selectedSub = child

        assertTrue("System back from detail must be intercepted", state.handleBackPress())
        assertNull("Selected subagent must clear back to directory list", state.selectedSub)
        assertEquals(1, state.items.size)
    }

    @Test
    fun `back press from subagent list does not intercept so sheet can dismiss to chat`() {
        val child = sampleSubagent("codex:euler-1")
        val state = SubagentInspectorState(
            initialItems = listOf(child),
            initialHydrated = true,
            initialObservedCounts = 1 to 1,
        )

        assertFalse("System back from list should fall through to sheet dismiss", state.handleBackPress())
        assertNull(state.selectedSub)
    }
}
