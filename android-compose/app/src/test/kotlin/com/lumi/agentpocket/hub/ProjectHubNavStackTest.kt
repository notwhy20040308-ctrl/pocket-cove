package com.lumi.agentpocket

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectHubNavStackTest {

    @Test
    fun initialStacksMatchEntryTabAndCoerceOutOfRange() {
        val overview = HubBackStack.initial(0)
        assertEquals(listOf(HubPage.Overview), overview.entries)
        assertEquals(HubPage.Overview, overview.current)
        assertTrue(overview.isOverview)
        assertFalse(overview.canPop)

        val issues = HubBackStack.initial(1)
        assertEquals(listOf(HubPage.Issues), issues.entries)
        assertEquals(HubPage.Issues, issues.current)
        assertFalse(issues.isOverview)
        assertFalse(issues.canPop)

        val ideas = HubBackStack.initial(2)
        assertEquals(listOf(HubPage.Ideas), ideas.entries)
        assertFalse(ideas.canPop)

        val swarm = HubBackStack.initial(3)
        assertEquals(listOf(HubPage.Swarm), swarm.entries)
        assertFalse(swarm.canPop)

        assertEquals(listOf(HubPage.Overview), HubBackStack.initial(-5).entries)
        assertEquals(listOf(HubPage.Collab), HubBackStack.initial(4).entries)
        assertEquals(listOf(HubPage.Collab), HubBackStack.initial(99).entries)
    }

    @Test
    fun drillDownFromOverviewThenBackPopsToOverviewThenDismisses() {
        val root = HubBackStack.initial(0)

        // Tap Issues card on Overview -> [Overview, Issues]
        val onIssues = root.push(HubPage.Issues)
        assertEquals(listOf(HubPage.Overview, HubPage.Issues), onIssues.entries)
        assertEquals(HubPage.Issues, onIssues.current)
        assertEquals(HubNavDirection.Forward, onIssues.lastDirection)
        assertTrue(onIssues.canPop)
        assertEquals(2, onIssues.depth)

        // First system edge-swipe back -> pops smoothly back to [Overview]
        val (backToOverview, firstHandled) = onIssues.popOrDismiss()
        assertTrue(firstHandled)
        assertEquals(listOf(HubPage.Overview), backToOverview.entries)
        assertEquals(HubPage.Overview, backToOverview.current)
        assertEquals(HubNavDirection.Backward, backToOverview.lastDirection)
        assertFalse(backToOverview.canPop)

        // Second system edge-swipe back on [Overview] -> dismisses sheet
        val (stillOverview, secondHandled) = backToOverview.popOrDismiss()
        assertFalse(secondHandled)
        assertEquals(listOf(HubPage.Overview), stillOverview.entries)
    }

    @Test
    fun directHomeTileEntryExitsSymmetricallyOnImmediateBack() {
        for ((tab, page) in listOf(1 to HubPage.Issues, 2 to HubPage.Ideas, 3 to HubPage.Swarm, 4 to HubPage.Collab)) {
            val direct = HubBackStack.initial(tab)
            assertEquals(listOf(page), direct.entries)
            assertFalse(direct.canPop)

            val (afterBack, handled) = direct.popOrDismiss()
            assertFalse("Direct entry to $page should dismiss immediately on back", handled)
            assertEquals(listOf(page), afterBack.entries)
        }
    }

    @Test
    fun directHomeTileToOverviewThenDrillDownToIdeasThenBackToOverview() {
        val directIssues = HubBackStack.initial(1)
        assertEquals(listOf(HubPage.Issues), directIssues.entries)
        assertFalse(directIssues.canPop)

        // Tap top-left `< 总览` -> sets stack to [Overview] with Backward transition
        val atOverview = directIssues.goToOverview()
        assertEquals(listOf(HubPage.Overview), atOverview.entries)
        assertEquals(HubNavDirection.Backward, atOverview.lastDirection)
        assertFalse(atOverview.canPop)

        // Drill down into Ideas -> [Overview, Ideas]
        val atIdeas = atOverview.push(HubPage.Ideas)
        assertEquals(listOf(HubPage.Overview, HubPage.Ideas), atIdeas.entries)
        assertEquals(HubNavDirection.Forward, atIdeas.lastDirection)
        assertTrue(atIdeas.canPop)

        // System back returns to Overview
        val (returnedOverview, handled) = atIdeas.popOrDismiss()
        assertTrue(handled)
        assertEquals(listOf(HubPage.Overview), returnedOverview.entries)
        assertEquals(HubNavDirection.Backward, returnedOverview.lastDirection)

        // Another back dismisses the sheet
        val (_, dismissHandled) = returnedOverview.popOrDismiss()
        assertFalse(dismissHandled)
    }

    @Test
    fun preventsDuplicatePushAndKeepsTwoLayerStackBounded() {
        val root = HubBackStack.initial(0)
        assertSame(root, root.push(HubPage.Overview))
        assertSame(root, root.goToOverview())

        val onIssues = root.push(HubPage.Issues)
        assertSame(onIssues, onIssues.push(HubPage.Issues))

        // Switching subpage while rooted at Overview keeps clean 2-layer stack [Overview, Swarm]
        val onSwarm = onIssues.push(HubPage.Swarm)
        assertEquals(listOf(HubPage.Overview, HubPage.Swarm), onSwarm.entries)
        assertEquals(2, onSwarm.depth)
        assertEquals(HubNavDirection.Forward, onSwarm.lastDirection)

        // Pushing Overview from a subpage collapses cleanly to [Overview]
        val backViaPush = onSwarm.push(HubPage.Overview)
        assertEquals(listOf(HubPage.Overview), backViaPush.entries)
        assertEquals(HubNavDirection.Backward, backViaPush.lastDirection)

        // Direct entry subpage deduplicates if same page is pushed again
        val directIssues = HubBackStack.initial(1)
        assertSame(directIssues, directIssues.push(HubPage.Issues))
        val stacked = directIssues.push(HubPage.Ideas)
        assertEquals(listOf(HubPage.Issues, HubPage.Ideas), stacked.entries)
        val deduped = stacked.push(HubPage.Issues)
        assertEquals(listOf(HubPage.Ideas, HubPage.Issues), deduped.entries)
    }

    @Test
    fun saverRoundTripsStackAndHandlesMalformedRestore() {
        val scope = SaverScope { true }
        val original = HubBackStack.initial(0).push(HubPage.Swarm)
        val saved = with(HubBackStack.Saver) { scope.save(original) }!!
        val restored = HubBackStack.Saver.restore(saved)
        assertEquals(original, restored)

        // Malformed / empty restore falls back cleanly to default Overview root
        assertEquals(HubBackStack(), HubBackStack.Saver.restore(emptyList()))
        assertEquals(HubBackStack(), HubBackStack.Saver.restore(listOf(99)))
    }
}
