package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class HomePositionMemoryTest {
    private val saved = mutableMapOf<String, String>()
    private fun open(gateway: String) = HomePositionMemory(gateway, saved::get) { key, value -> saved[key] = value }
    private val ids = (1..12).map { "session-$it" }

    @Test fun aNewSkinOrProcessRestoresTabSeventhSessionAndOffsetByIdentity() {
        val first = open("gateway-a")
        assertEquals(HomeSessionsTab.RECENT, first.tab)
        first.tab = HomeSessionsTab.RUNNING
        first.save("RUNNING", HomeScrollAnchor(ids, 6, 13))
        first.save("PINNED", HomeScrollAnchor(ids.reversed(), 8, 7))
        val reopened = open("gateway-a")
        assertEquals(HomeSessionsTab.RUNNING, reopened.tab)
        val anchor = reopened.anchor("RUNNING")!!
        val reordered = listOf("new-session") + ids
        assertEquals("session-7", reordered[anchor.resolve(reordered)])
        assertEquals(13, anchor.offset)
        assertEquals(7, reopened.anchor("PINNED")!!.offset)
        assertEquals(HomeSessionsTab.RECENT, open("gateway-b").tab)
        assertNull(open("gateway-b").anchor("RUNNING"))
    }

    @Test fun whenMultipleRunningSessionsFinishChooseClosestSurvivingFormerNeighbor() {
        val anchor = HomeScrollAnchor(ids, 6, 9)
        val remaining = listOf(ids[11], ids[3], ids[8], ids[0])
        assertEquals(ids[8], remaining[anchor.resolve(remaining)])
        assertEquals(0, anchor.resolve(emptyList()))
        assertEquals(1, anchor.resolve(listOf("x", "y")))
    }

    @Test fun sectionAnchorFollowsHotLayoutOrderAndOptionalUpdateBanner() {
        val first = open("a")
        val sections = listOf("sessions", "quota", "projects")
        first.save("sections", HomeScrollAnchor(sections, 1, 53))
        val order = listOf("update", "projects", "sessions", "quota")
        val anchor = open("a").anchor("sections")!!
        assertEquals("quota", order[anchor.resolve(order)])
        assertEquals(53, anchor.offset)
    }
}
