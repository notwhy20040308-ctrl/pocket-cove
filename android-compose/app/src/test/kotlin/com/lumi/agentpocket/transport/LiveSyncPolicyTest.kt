package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSyncPolicyTest {

    @Test
    fun shouldStartOnlyWhenEnabledAllowedOnlineAndPcBusy() {
        assertFalse(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = false,
                notificationsAllowed = true,
                hasActiveSession = true,
                hasPendingInteractions = false,
                hasRecentSubmission = false,
                offlineDemo = false
            )
        )
        assertFalse(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = false,
                hasActiveSession = true,
                hasPendingInteractions = true,
                hasRecentSubmission = true,
                offlineDemo = false
            )
        )
        assertFalse(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = true,
                hasActiveSession = true,
                hasPendingInteractions = true,
                hasRecentSubmission = false,
                offlineDemo = true
            )
        )
        assertFalse(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = true,
                hasActiveSession = false,
                hasPendingInteractions = false,
                hasRecentSubmission = false,
                offlineDemo = false
            )
        )
        assertTrue(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = true,
                hasActiveSession = true,
                hasPendingInteractions = false,
                hasRecentSubmission = false,
                offlineDemo = false
            )
        )
        assertTrue(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = true,
                hasActiveSession = false,
                hasPendingInteractions = true,
                hasRecentSubmission = false,
                offlineDemo = false
            )
        )
        assertTrue(
            LiveSyncPolicy.shouldStartOnBackground(
                enabled = true,
                notificationsAllowed = true,
                hasActiveSession = false,
                hasPendingInteractions = false,
                hasRecentSubmission = true,
                offlineDemo = false
            )
        )
    }

    @Test
    fun activeAndPendingResetIdleGraceAndPollFast() {
        val startedIdle = LiveSyncPolicy.LoopState(idleSinceMs = 10_000L, consecutiveErrors = 3)
        val dec = LiveSyncPolicy.evaluateTick(
            state = startedIdle,
            activeCount = 2,
            pendingCount = 1,
            nowMs = 50_000L,
            networkError = false
        ) as LiveSyncPolicy.TickDecision.Continue

        assertEquals(LiveSyncPolicy.Mode.ACTIVE, dec.mode)
        assertEquals(LiveSyncPolicy.ACTIVE_POLL_INTERVAL_MS, dec.nextDelayMs)
        assertEquals(2, dec.activeCount)
        assertEquals(1, dec.pendingCount)
        assertNull(dec.nextState.idleSinceMs)
        assertEquals(0, dec.nextState.consecutiveErrors)
    }

    @Test
    fun idleTransitionsToGraceAndAutoStopsAfterGraceWindow() {
        val busy = LiveSyncPolicy.LoopState(lastActiveCount = 1, lastPendingCount = 0)
        val t0 = 100_000L
        val d1 = LiveSyncPolicy.evaluateTick(busy, activeCount = 0, pendingCount = 0, nowMs = t0, networkError = false)
            as LiveSyncPolicy.TickDecision.Continue
        assertEquals(LiveSyncPolicy.Mode.IDLE_GRACE, d1.mode)
        assertEquals(LiveSyncPolicy.GRACE_POLL_INTERVAL_MS, d1.nextDelayMs)
        assertEquals(t0, d1.nextState.idleSinceMs)

        // Still inside grace window
        val d2 = LiveSyncPolicy.evaluateTick(
            d1.nextState,
            activeCount = 0,
            pendingCount = 0,
            nowMs = t0 + LiveSyncPolicy.IDLE_GRACE_MS - 1_000L,
            networkError = false
        ) as LiveSyncPolicy.TickDecision.Continue
        assertEquals(LiveSyncPolicy.Mode.IDLE_GRACE, d2.mode)

        // Reaches grace threshold -> clean Stop
        val d3 = LiveSyncPolicy.evaluateTick(
            d2.nextState,
            activeCount = 0,
            pendingCount = 0,
            nowMs = t0 + LiveSyncPolicy.IDLE_GRACE_MS,
            networkError = false
        ) as LiveSyncPolicy.TickDecision.Stop
        assertEquals("idle_grace_elapsed", d3.reason)
    }

    @Test
    fun consecutiveNetworkErrorsStopGracefullyAtThreshold() {
        var state = LiveSyncPolicy.LoopState(lastActiveCount = 1)
        for (i in 1 until LiveSyncPolicy.MAX_CONSECUTIVE_ERRORS) {
            val dec = LiveSyncPolicy.evaluateTick(state, activeCount = 0, pendingCount = 0, nowMs = i * 10_000L, networkError = true)
                as LiveSyncPolicy.TickDecision.Continue
            assertEquals(i, dec.nextState.consecutiveErrors)
            assertEquals(LiveSyncPolicy.ERROR_POLL_INTERVAL_MS, dec.nextDelayMs)
            state = dec.nextState
        }
        val finalDec = LiveSyncPolicy.evaluateTick(state, activeCount = 0, pendingCount = 0, nowMs = 999_000L, networkError = true)
            as LiveSyncPolicy.TickDecision.Stop
        assertEquals("unreachable", finalDec.reason)
    }

    @Test
    fun dynamicConfiguredPollIntervalsAreHonoredAndClamped() {
        assertEquals(10, LiveSyncPolicy.clampPrimarySec(2))
        assertEquals(120, LiveSyncPolicy.clampPrimarySec(120))
        assertEquals(300, LiveSyncPolicy.clampPrimarySec(999))
        assertEquals(30, LiveSyncPolicy.clampSecondarySec(5))
        assertEquals(180, LiveSyncPolicy.clampSecondarySec(180))
        assertEquals(600, LiveSyncPolicy.clampSecondarySec(1200))

        val dec = LiveSyncPolicy.evaluateTick(
            state = LiveSyncPolicy.LoopState(),
            activeCount = 1,
            pendingCount = 0,
            nowMs = 1_000L,
            networkError = false,
            activePollIntervalMs = 60_000L,
            gracePollIntervalMs = 90_000L
        ) as LiveSyncPolicy.TickDecision.Continue
        assertEquals(60_000L, dec.nextDelayMs)
    }
}
