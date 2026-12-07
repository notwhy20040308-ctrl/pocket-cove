package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRouteRecoveryTest {
    @Test
    fun shortStreamsUseTheSameFailureBudgetAsFailedHandshakes() {
        val recovery = StreamRouteRecovery()
        // Three interruptions with no sustained SSE traffic exhaust LAN for this round.
        repeat(2) {
            assertEquals(550, recovery.retryDelay("lan", false))
            assertTrue(recovery.eligible("lan"))
        }
        assertEquals(1200, recovery.retryDelay("lan", false))
        assertFalse(recovery.eligible("lan"))
        assertTrue(recovery.eligible("relay"))
        assertEquals(350, recovery.retryDelay("relay", true))
        assertTrue(recovery.eligible("lan"))
        assertTrue(recovery.eligible("relay"))
    }

    @Test
    fun rejectedRouteDoesNotBlockAnotherRouteAndCanRecoverAfterAnOutage() {
        val recovery = StreamRouteRecovery()
        recovery.reject("relay")
        assertFalse(recovery.eligible("relay"))
        assertTrue(recovery.eligible("lan"))
        repeat(3) { recovery.retryDelay("lan", false) }
        recovery.nextRound()
        assertTrue(recovery.eligible("lan"))
        assertTrue(recovery.eligible("relay"))
    }

    @Test
    fun allDefinitiveRejectionsStayRejectedAtRoundBoundary() {
        val recovery = StreamRouteRecovery()
        recovery.reject("relay")
        recovery.reject("lan")
        recovery.nextRound()
        assertFalse(recovery.eligible("relay"))
        assertFalse(recovery.eligible("lan"))
    }
}
