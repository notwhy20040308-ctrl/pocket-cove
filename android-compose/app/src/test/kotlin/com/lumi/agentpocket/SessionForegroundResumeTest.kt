package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionForegroundResumeTest {

    @Test
    fun streamHandleTracksLastActivityAgeAccurately() {
        val handle = PocketStreamClient.StreamHandle()
        assertEquals(Long.MAX_VALUE, handle.lastActivityAgeMs(10_000L))

        handle.markActivity(10_000L)
        assertEquals(0L, handle.lastActivityAgeMs(10_000L))
        assertEquals(2_500L, handle.lastActivityAgeMs(12_500L))
        assertEquals(0L, handle.lastActivityAgeMs(9_000L))
    }

    @Test
    fun foregroundResumeDoesNotFlashReconnectingBeforeProbeWhenPreviouslyOnline() {
        assertFalse(
            SessionHistoryController.shouldShowReconnectingBeforeResumeProbe(
                isOfflineOrStale = false,
                hasStreamNotice = false,
            )
        )
        assertTrue(
            SessionHistoryController.shouldShowReconnectingBeforeResumeProbe(
                isOfflineOrStale = true,
                hasStreamNotice = false,
            )
        )
        assertTrue(
            SessionHistoryController.shouldShowReconnectingBeforeResumeProbe(
                isOfflineOrStale = false,
                hasStreamNotice = true,
            )
        )
    }

    @Test
    fun streamStatusClassifierOnlyMapsExplicitReconnectToReconnectingNotice() {
        assertEquals(
            StreamCursorNoticeKind.NONE,
            SessionHistoryController.classifyStreamStatusNotice(SessionHistoryController.SSE_CONNECTED_STATUS)
        )
        assertEquals(
            StreamCursorNoticeKind.NONE,
            SessionHistoryController.classifyStreamStatusNotice("")
        )
        assertEquals(
            StreamCursorNoticeKind.NONE,
            SessionHistoryController.classifyStreamStatusNotice("正在同步最新消息")
        )
        assertEquals(
            StreamCursorNoticeKind.RECONNECTING,
            SessionHistoryController.classifyStreamStatusNotice(SessionHistoryController.SSE_RECONNECTING_STATUS)
        )
    }

    @Test
    fun onlyFreshBytesInTheCurrentChatAndConnectionOutweighAFailedDirectoryRead() {
        val evidence = ChatStreamConnectionEvidence("codex:current", 5L, 10_000L)
        assertTrue(evidence.isFresh("codex:current", 5L, 30_000L))
        assertFalse(evidence.isFresh("codex:other", 5L, 30_000L))
        assertFalse(evidence.isFresh("codex:current", 6L, 30_000L))
        assertFalse(evidence.isFresh("codex:current", 5L, 36_000L))
    }

    @Test
    fun offlineConnectionWithFreshSseStillRunsHealthProbeAndRecoversOnline() {
        val current = PocketModels.ConnectionMeta().apply {
            online = true
            stale = false
            via = "lan"
        }
        val cached = PocketModels.ConnectionMeta().apply {
            online = false
            stale = true
            via = "lan"
        }
        assertTrue(shouldRunDirectoryHealthProbe(needsHealthRead = true, current = cached, hasFreshChatStream = true))
        assertFalse(shouldRunDirectoryHealthProbe(needsHealthRead = true, current = current, hasFreshChatStream = true))

        val recoveredFromSse = resolveDirectoryConnection(cached, cached, liveChat = true, health = null)
        assertTrue(recoveredFromSse.online)
        assertFalse(recoveredFromSse.stale)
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
