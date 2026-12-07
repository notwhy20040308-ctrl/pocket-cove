package com.lumi.agentpocket

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForceReconnectLogicTest {

    @Test
    fun resolveReconnectMetaUpdateMarksOnlineAndAppliesFreshRttAndChannel() {
        val update = resolveReconnectMetaUpdate(
            connected = true,
            reportedChannel = "lan",
            activeEndpointChannel = "relay",
            previousVia = "relay_cache",
            observedRttMs = 24L,
            previousRttMs = 180L,
            observedAt = "2026-12-06T04:00:00Z",
        )
        assertTrue(update.online)
        assertFalse(update.stale)
        assertEquals("lan", update.via)
        assertEquals("2026-12-06T04:00:00Z", update.observedAt)
        assertEquals(24L, update.rttMs)
    }

    @Test
    fun resolveReconnectMetaUpdateFallsBackToActiveEndpointThenPreviousVia() {
        val fromActiveEndpoint = resolveReconnectMetaUpdate(
            connected = true,
            reportedChannel = "  ",
            activeEndpointChannel = "direct_mtls",
            previousVia = "relay",
            observedRttMs = 0L,
            previousRttMs = 42L,
            observedAt = "2026-12-06T04:01:00Z",
        )
        assertEquals("direct_mtls", fromActiveEndpoint.via)
        assertEquals(42L, fromActiveEndpoint.rttMs)

        val fromPreviousVia = resolveReconnectMetaUpdate(
            connected = false,
            reportedChannel = null,
            activeEndpointChannel = "",
            previousVia = "relay",
            observedRttMs = 15L,
            previousRttMs = 95L,
            observedAt = "2026-12-06T04:02:00Z",
        )
        assertFalse(fromPreviousVia.online)
        assertTrue(fromPreviousVia.stale)
        assertEquals("relay", fromPreviousVia.via)
        assertEquals(95L, fromPreviousVia.rttMs)
    }

    @Test
    fun resolveReconnectMetaUpdateDefaultsToLanWhenAllChannelsBlank() {
        val update = resolveReconnectMetaUpdate(
            connected = false,
            reportedChannel = "",
            activeEndpointChannel = null,
            previousVia = " ",
            observedRttMs = -1L,
            previousRttMs = -1L,
            observedAt = "2026-12-06T04:03:00Z",
        )
        assertFalse(update.online)
        assertTrue(update.stale)
        assertEquals("lan", update.via)
        assertEquals(-1L, update.rttMs)
    }

    @Test
    fun forceReconnectAlwaysReconnectsActiveChatEvenOnSameRouteWithFreshStream() {
        assertTrue(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = "codex:session-1",
                forceReconnect = true,
                previousChannel = "lan",
                previousBaseUrl = "http://192.168.1.5:8899",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.5:8899",
                hasFreshChatStream = true,
            )
        )
    }

    @Test
    fun forceReconnectSkipsHistoryResetWhenNoActiveChatAndRouteUnchanged() {
        assertFalse(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = null,
                forceReconnect = true,
                previousChannel = "lan",
                previousBaseUrl = "http://192.168.1.5:8899",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.5:8899",
                hasFreshChatStream = false,
            )
        )
    }

    @Test
    fun probeHealthReconnectsActiveChatWhenStreamIsNotFreshOnSameLanRoute() {
        assertTrue(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = "antigravity:session-2",
                forceReconnect = false,
                previousChannel = "lan",
                previousBaseUrl = "http://192.168.1.5:8899",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.5:8899",
                hasFreshChatStream = false,
            )
        )
    }

    @Test
    fun probeHealthKeepsFreshStreamIntactWhenRouteUnchanged() {
        assertFalse(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = "antigravity:session-2",
                forceReconnect = false,
                previousChannel = "lan",
                previousBaseUrl = "http://192.168.1.5:8899",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.5:8899",
                hasFreshChatStream = true,
            )
        )
    }

    @Test
    fun probeHealthReconnectsWheneverChannelOrBaseUrlChanges() {
        assertTrue(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = "codex:session-1",
                forceReconnect = false,
                previousChannel = "relay",
                previousBaseUrl = "https://relay.example.com",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.5:8899",
                hasFreshChatStream = true,
            )
        )
        assertTrue(
            shouldReconnectActiveChatAfterProbe(
                activeSessionId = null,
                forceReconnect = false,
                previousChannel = "lan",
                previousBaseUrl = "http://192.168.1.5:8899",
                currentChannel = "lan",
                currentBaseUrl = "http://192.168.1.6:8899",
                hasFreshChatStream = false,
            )
        )
    }

    @Test
    fun connectionProbeCoordinatorCoalescesConcurrentForcedReconnectsAndTracksBusyState() = runBlocking {
        val coordinator = ConnectionProbeCoordinator()
        val gate = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        val executions = AtomicInteger(0)

        assertFalse(coordinator.reconnecting.value)

        val first = coordinator.launchSingleFlightForced(this) {
            executions.incrementAndGet()
            started.complete(Unit)
            gate.await()
        }
        started.await()
        assertTrue(coordinator.reconnecting.value)
        assertEquals(1, executions.get())

        val second = coordinator.launchSingleFlightForced(this) {
            executions.incrementAndGet()
            "duplicate-should-not-run"
        }
        assertSame(first, second)
        assertTrue(coordinator.reconnecting.value)
        assertEquals(1, executions.get())

        gate.complete("lan:18ms")
        assertEquals("lan:18ms", first.await())
        assertEquals("lan:18ms", second.await())
        assertEquals(1, executions.get())
        assertFalse(coordinator.reconnecting.value)

        // After completion, a subsequent forced reconnect starts a fresh probe.
        val third = coordinator.launchSingleFlightForced(this) {
            executions.incrementAndGet()
            "lan:12ms"
        }
        assertEquals("lan:12ms", third.await())
        assertEquals(2, executions.get())
        assertFalse(coordinator.reconnecting.value)
    }

    @Test
    fun connectionProbeCoordinatorRejectsStaleGenerationFromOverwritingNewerProbe() = runBlocking {
        val coordinator = ConnectionProbeCoordinator()
        val slowHealthGate = CompletableDeferred<Unit>()

        val olderGen = coordinator.nextGeneration()
        assertTrue(coordinator.isLatest(olderGen))

        val forcedResult = coordinator.launchSingleFlightForced(this) { forcedGen ->
            assertTrue(forcedGen > olderGen)
            assertTrue(coordinator.isLatest(forcedGen))
            assertFalse(coordinator.isLatest(olderGen))
            forcedGen
        }
        val newerGen = forcedResult.await()
        assertTrue(coordinator.isLatest(newerGen))
        assertFalse(coordinator.isLatest(olderGen))

        slowHealthGate.complete(Unit)
        slowHealthGate.await()
        // Late-finishing older probe is still rejected after completion.
        assertFalse(coordinator.isLatest(olderGen))
        assertTrue(coordinator.isLatest(newerGen))
    }

    @Test
    fun localizedPaletteLabelResMapsDistinctResourcesForGlassNightPaperNightAndDay() {
        val glassNightMint = DreamColors.localizedPaletteLabelRes("liquid_glass", "mint", nightMode = true)
        val glassNightSky = DreamColors.localizedPaletteLabelRes("liquid_glass", "sky", nightMode = true)
        val glassNightCream = DreamColors.localizedPaletteLabelRes("liquid_glass", "cream", nightMode = true)

        val paperNightMint = DreamColors.localizedPaletteLabelRes("paper_journal", "mint", nightMode = true)
        val paperNightSky = DreamColors.localizedPaletteLabelRes("paper_journal", "sky", nightMode = true)
        val paperNightCream = DreamColors.localizedPaletteLabelRes("paper_journal", "cream", nightMode = true)

        val dayMint = DreamColors.localizedPaletteLabelRes("liquid_glass", "mint", nightMode = false)
        val daySky = DreamColors.localizedPaletteLabelRes("liquid_glass", "sky", nightMode = false)
        val dayCream = DreamColors.localizedPaletteLabelRes("liquid_glass", "cream", nightMode = false)

        assertEquals(R.string.settings_palette_glass_night_mint, glassNightMint)
        assertEquals(R.string.settings_palette_glass_night_sky, glassNightSky)
        assertEquals(R.string.settings_palette_glass_night_cream, glassNightCream)

        assertEquals(R.string.settings_palette_paper_night_mint, paperNightMint)
        assertEquals(R.string.settings_palette_paper_night_sky, paperNightSky)
        assertEquals(R.string.settings_palette_paper_night_cream, paperNightCream)

        assertEquals(R.string.settings_palette_mint, dayMint)
        assertEquals(R.string.settings_palette_sky, daySky)
        assertEquals(R.string.settings_palette_cream, dayCream)
        assertEquals(dayMint, DreamColors.localizedPaletteLabelRes("paper_journal", "mint", nightMode = false))
        assertEquals(daySky, DreamColors.localizedPaletteLabelRes("paper_journal", "sky", nightMode = false))
        assertEquals(dayCream, DreamColors.localizedPaletteLabelRes("paper_journal", "cream", nightMode = false))

        val allNine = setOf(
            glassNightMint, glassNightSky, glassNightCream,
            paperNightMint, paperNightSky, paperNightCream,
            dayMint, daySky, dayCream,
        )
        assertEquals(9, allNine.size)
    }

    @Test
    fun authoritativeAutoRecoveryTriggersOnNetworkSwitchOfflineDegradedRttOrLongBackground() {
        assertFalse(
            shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = false,
                currentlyOffline = false,
                rttMs = 320L,
                fromForegroundResume = false,
            )
        )
        assertTrue(
            shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = true,
                currentlyOffline = false,
                rttMs = 320L,
                fromForegroundResume = false,
            )
        )
        assertTrue(
            shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = false,
                currentlyOffline = true,
                rttMs = 320L,
                fromForegroundResume = false,
            )
        )
        assertTrue(
            shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = false,
                currentlyOffline = false,
                rttMs = HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS,
                fromForegroundResume = false,
            )
        )
        assertTrue(
            shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = false,
                currentlyOffline = false,
                rttMs = 320L,
                fromForegroundResume = true,
            )
        )

        val wifiOnly = computeTransportMaskFromFlags(hasWifi = true, hasCellular = false, hasVpn = false, hasEthernet = false)
        val wifiVpn = computeTransportMaskFromFlags(hasWifi = true, hasCellular = false, hasVpn = true, hasEthernet = false)
        val cellVpn = computeTransportMaskFromFlags(hasWifi = false, hasCellular = true, hasVpn = true, hasEthernet = false)
        assertTrue(wifiOnly != wifiVpn)
        assertTrue(wifiVpn != cellVpn)
    }
}
