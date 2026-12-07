package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class JumpOutlineActionTest {
    @Test fun repeatedTapsOpenOnceAndBackAllowsReopeningAtTheSameAnchor() {
        val continuity = ChatContinuity()
        val anchor = ReadingAnchor("a", listOf("b", "a"), null, 0, 24, false)
        continuity.reading = anchor
        var fetches = 0
        val fetch = { fetches++; Unit }
        continuity.openOutline(fetch)
        continuity.openOutline(fetch)
        assertTrue(continuity.showOutlineSheet.value)
        assertEquals(1, fetches)
        continuity.showOutlineSheet.value = false
        continuity.openOutline(fetch)
        assertEquals(2, fetches)
        assertSame(anchor, continuity.reading)
    }

}
