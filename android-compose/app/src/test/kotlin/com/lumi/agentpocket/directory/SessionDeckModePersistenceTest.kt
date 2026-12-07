package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDeckModePersistenceTest {

    @Test
    fun storedGroupsModeDefaultsTrueAndHonorsExplicitFlatMode() {
        assertTrue(parseStoredGroupsMode(""))
        assertTrue(parseStoredGroupsMode("1"))
        assertTrue(parseStoredGroupsMode("true"))
        assertFalse(parseStoredGroupsMode("0"))
        assertFalse(parseStoredGroupsMode(" 0 "))
    }

    @Test
    fun storedSessionsTabIndexClampsOutOfRangeValues() {
        assertEquals(HomeSessionsTab.DEFAULT_INDEX, parseStoredSessionsTabIndex(""))
        assertEquals(HomeSessionsTab.DEFAULT_INDEX, parseStoredSessionsTabIndex("bad"))
        assertEquals(0, parseStoredSessionsTabIndex("0"))
        assertEquals(2, parseStoredSessionsTabIndex("2"))
        assertEquals(HomeSessionsTab.fromIndex(99).pageIndex, parseStoredSessionsTabIndex("99"))
    }

    @Test
    fun deckActionsPersistsModeAndTabSelection() {
        val persistedModes = mutableListOf<Boolean>()
        val persistedTabs = mutableListOf<Int>()
        val deck = DeckActions(
            initialDirectory = GroupDirectory(),
            initialHost = "PC",
            initialOnline = true,
            initialShowGroupsMode = false,
            onShowGroupsModeChange = { persistedModes.add(it) },
            initialSessionsTabIndex = 0,
            onSessionsTabIndexChange = { persistedTabs.add(it) },
            hosts = {},
            organize = {},
            archive = {},
            openMember = {},
        )

        assertFalse(deck.showGroupsMode)
        assertEquals(0, deck.sessionsTabIndex)

        deck.selectGroupsMode(true)
        assertTrue(deck.showGroupsMode)
        assertEquals(listOf(true), persistedModes)

        deck.selectGroupsMode(false)
        assertFalse(deck.showGroupsMode)
        assertEquals(listOf(true, false), persistedModes)

        deck.selectSessionsTab(2)
        assertEquals(2, deck.sessionsTabIndex)
        assertEquals(listOf(2), persistedTabs)
    }
}
