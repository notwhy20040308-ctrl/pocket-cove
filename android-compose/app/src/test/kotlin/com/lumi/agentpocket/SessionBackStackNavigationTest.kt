package com.lumi.agentpocket

import com.lumi.agentpocket.core.theme.SessionNavigationController
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Unified session back stack & one-step Back-to-Home tests (ISS-246 / P-1KO).
 */
class SessionBackStackNavigationTest {

    private fun session(id: String) = PocketModels.SessionItem().apply {
        this.id = id
        capabilities.add("read")
        raw = JSONObject()
    }

    private class Harness(
        private val resolvable: Map<String, PocketModels.SessionItem> = emptyMap(),
        maxDepth: Int = SessionReferenceNavigation.DEFAULT_MAX_DEPTH
    ) {
        var active: PocketModels.SessionItem? = null
        var accountGen: Int = 1
        var openCalls: Int = 0
        var uiDepth: Int = 0
        val depthHistory = mutableListOf<Int>()

        val nav = SessionReferenceNavigation(
            active = { active },
            account = { accountGen },
            resolve = { resolvable[it] },
            open = { target ->
                openCalls++
                active = target
            },
            unavailable = { fail("Unexpected unavailable session") },
            onDepthChanged = { depth ->
                uiDepth = depth
                depthHistory += depth
            },
            maxDepth = maxDepth
        )

        fun openChat(target: PocketModels.SessionItem) {
            nav.clear()
            openCalls++
            active = target
        }

        fun openNestedChat(target: PocketModels.SessionItem, reading: ReadingAnchor? = null) {
            nav.openNested(target, reading)
        }

        suspend fun openSessionReference(sourceId: String, targetId: String, reading: ReadingAnchor? = null) {
            nav.follow(sourceId, targetId, reading)
        }

        fun closeChat() {
            if (nav.back()) return
            uiDepth = 0
            active = null
        }

        fun closeChatToHome() {
            nav.clear()
            uiDepth = 0
            active = null
        }
    }

    @Test
    fun homeToParentToSubagentAndBackReturnsToParentThenHome() {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val h = Harness()

        // Home -> Parent A (depth = 0)
        h.openChat(parentA)
        assertSame(parentA, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)

        // Parent A -> Subagent B (depth = 1)
        h.openNestedChat(subagentB)
        assertSame(subagentB, h.active)
        assertEquals(1, h.nav.depth)
        assertEquals(1, h.uiDepth)

        // Back -> Parent A (depth = 0)
        h.closeChat()
        assertSame(parentA, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)

        // Back -> Home (active = null, depth = 0)
        h.closeChat()
        assertNull(h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)
    }

    @Test
    fun multiHopParentSubagentLinkUnwindsInExactLifoOrder() = runBlocking {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val linkC = session("codex:link-c")
        val h = Harness(resolvable = mapOf(linkC.id to linkC))

        // Home -> Parent A (depth = 0)
        h.openChat(parentA)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)

        // Parent A -> Subagent B (depth = 1)
        h.openNestedChat(subagentB)
        assertSame(subagentB, h.active)
        assertEquals(1, h.nav.depth)
        assertEquals(1, h.uiDepth)

        // Subagent B -> Link C (depth = 2)
        h.openSessionReference(subagentB.id, linkC.id, null)
        assertSame(linkC, h.active)
        assertEquals(2, h.nav.depth)
        assertEquals(2, h.uiDepth)

        // Back -> Subagent B (depth = 1)
        h.closeChat()
        assertSame(subagentB, h.active)
        assertEquals(1, h.nav.depth)
        assertEquals(1, h.uiDepth)

        // Back -> Parent A (depth = 0)
        h.closeChat()
        assertSame(parentA, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)

        // Back -> Home
        h.closeChat()
        assertNull(h.active)
        assertEquals(0, h.nav.depth)
    }

    @Test
    fun readingAnchorIsPreservedWhenReturningToParentAndIntermediateSessions() = runBlocking {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val linkC = session("codex:link-c")
        val readingA = ReadingAnchor("turn-a", listOf("turn-a"), null, 3, 42, false)
        val readingB = ReadingAnchor("turn-b", listOf("turn-b"), null, 1, 18, true)
        val h = Harness(resolvable = mapOf(linkC.id to linkC))

        h.openChat(parentA)
        h.openNestedChat(subagentB, readingA)
        h.openSessionReference(subagentB.id, linkC.id, readingB)

        // Return to B -> restores readingB once
        h.closeChat()
        assertSame(subagentB, h.active)
        assertEquals(readingB, h.nav.takeReading(subagentB.id))
        assertNull(h.nav.takeReading(subagentB.id))

        // Return to A -> restores readingA once
        h.closeChat()
        assertSame(parentA, h.active)
        assertEquals(readingA, h.nav.takeReading(parentA.id))
        assertNull(h.nav.takeReading(parentA.id))
    }

    @Test
    fun closeChatToHomeClearsMultiHopStackInOneStep() = runBlocking {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val linkC = session("codex:link-c")
        val readingA = ReadingAnchor("turn-a", listOf("turn-a"), null, 2, 12, false)
        val h = Harness(resolvable = mapOf(linkC.id to linkC))

        h.openChat(parentA)
        h.openNestedChat(subagentB, readingA)
        h.openSessionReference(subagentB.id, linkC.id, null)
        assertEquals(2, h.nav.depth)
        assertEquals(2, h.uiDepth)

        val controller = SessionNavigationController(
            backStackDepth = h.uiDepth,
            onBackToHome = { h.closeChatToHome() }
        )
        assertEquals(2, controller.backStackDepth)

        // One-step Back to Home
        controller.onBackToHome()
        assertNull(h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)
        assertNull(h.nav.takeReading(parentA.id))
        assertFalse(h.nav.back())
    }

    @Test
    fun openingSameSessionTwiceDoesNotPushDuplicateSelfLoopEntry() {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val h = Harness()

        // Same session at depth 0
        h.openChat(parentA)
        val opensBefore = h.openCalls
        h.openNestedChat(parentA)
        assertSame(parentA, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)
        assertEquals(opensBefore, h.openCalls)

        // Same session while nested at depth 1 preserves parent link without self-loop
        h.openNestedChat(subagentB)
        assertEquals(1, h.nav.depth)
        val opensAtSubagent = h.openCalls
        h.openNestedChat(subagentB)
        assertSame(subagentB, h.active)
        assertEquals(1, h.nav.depth)
        assertEquals(opensAtSubagent, h.openCalls)

        // Consecutive manual push of the same active session does not duplicate
        val reading1 = ReadingAnchor("t1", listOf("t1"), null, 0, 5, false)
        val reading2 = ReadingAnchor("t2", listOf("t2"), null, 1, 9, false)
        h.closeChat()
        assertSame(parentA, h.active)
        assertTrue(h.nav.push(parentA.id, reading1))
        assertEquals(1, h.nav.depth)
        assertFalse(h.nav.push(parentA.id, reading2))
        assertEquals(1, h.nav.depth)
    }

    @Test
    fun openingFromHomeClearsAnyStaleStack() {
        val parentA = session("codex:parent-a")
        val subagentB = session("codex:subagent-b")
        val freshC = session("codex:fresh-c")
        val h = Harness()

        // Build a nested stack, then simulate returning to Home with stale stack entries
        h.openChat(parentA)
        h.openNestedChat(subagentB)
        assertEquals(1, h.nav.depth)
        h.active = null

        // Opening via openNestedChat from Home clears stale stack and starts at depth 0
        h.openNestedChat(freshC)
        assertSame(freshC, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)
        assertFalse(h.nav.back())

        // Ordinary openChat also clears any existing multi-hop stack
        h.openNestedChat(subagentB)
        assertEquals(1, h.nav.depth)
        h.openChat(parentA)
        assertSame(parentA, h.active)
        assertEquals(0, h.nav.depth)
        assertEquals(0, h.uiDepth)
    }

    @Test
    fun nestedBackStackCapsDepthAtSixteenAndPreservesMostRecentHops() {
        val sessions = (0..20).map { session("codex:s-$it") }
        val h = Harness()

        h.openChat(sessions[0])
        for (i in 1..20) {
            h.openNestedChat(sessions[i])
            val expectedDepth = minOf(i, SessionReferenceNavigation.DEFAULT_MAX_DEPTH)
            assertEquals(expectedDepth, h.nav.depth)
            assertEquals(expectedDepth, h.uiDepth)
        }
        assertSame(sessions[20], h.active)
        assertEquals(16, h.nav.depth)

        // Unwind the 16 most recent hops: 19 down to 4
        for (expectedIdx in 19 downTo 4) {
            h.closeChat()
            assertSame(sessions[expectedIdx], h.active)
            assertEquals(expectedIdx - 4, h.nav.depth)
        }
        // Next back exits to Home
        h.closeChat()
        assertNull(h.active)
        assertEquals(0, h.nav.depth)
    }

    @Test
    fun mainActivityAndViewModelWireUnifiedNavigationControllerAndNestedJumps() {
        val uiStateSrc = File("src/main/kotlin/com/lumi/agentpocket/ui/AgentPocketUiState.kt").readText()
        assertTrue(
            "AgentPocketUiState must expose sessionBackStackDepth",
            uiStateSrc.contains("val sessionBackStackDepth: Int = 0")
        )

        val vmSrc = File("src/main/kotlin/com/lumi/agentpocket/ui/AgentPocketViewModel.kt").readText()
        assertTrue(
            "AgentPocketViewModel must expose openNestedChat",
            vmSrc.contains("fun openNestedChat(")
        )
        assertTrue(
            "AgentPocketViewModel must expose closeChatToHome",
            vmSrc.contains("fun closeChatToHome()")
        )

        val mainSrc = File("src/main/kotlin/com/lumi/agentpocket/MainActivity.kt").readText()
        assertTrue(
            "MainActivity must provide LocalSessionNavigationController",
            mainSrc.contains("LocalSessionNavigationController provides remember(state.sessionBackStackDepth)")
        )
        assertTrue(
            "MainActivity must wire onBackToHome to vm.closeChatToHome()",
            mainSrc.contains("onBackToHome = { vm.closeChatToHome() }")
        )
        assertTrue(
            "MainActivity BackHandler must call vm.closeChat()",
            mainSrc.contains("state.activeSession != null -> vm.closeChat()")
        )
        assertTrue(
            "MainActivity Home screen must keep onOpenSession = vm::openChat",
            mainSrc.contains("onOpenSession = vm::openChat")
        )
        val nestedCallCount = Regex("vm\\.openNestedChat\\(").findAll(mainSrc).count()
        assertEquals(
            "MainActivity should wire OpenSubagentSession, UsageHeatmapSheet, and ProjectHubSheet to vm.openNestedChat",
            3,
            nestedCallCount
        )
    }
}
