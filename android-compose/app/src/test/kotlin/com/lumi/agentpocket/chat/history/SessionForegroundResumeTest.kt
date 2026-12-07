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
    fun foregroundResumeForcesFastCatchupAfterBackgroundOrSilentSse() {
        // A brief overlay within the heartbeat window keeps the current stream.
        assertFalse(
            SessionHistoryController.shouldForceForegroundSyncOnResume(
                streamAlreadyLive = true,
                isOfflineOrStale = false,
                hasStreamNotice = false,
                wasBackgroundedMs = 400L,
                sseSilenceMs = 17_000L,
            )
        )

        // The system picker briefly covers the app, but the live stream still delivers bytes.
        assertFalse(
            SessionHistoryController.shouldForceForegroundSyncOnResume(
                streamAlreadyLive = true,
                isOfflineOrStale = false,
                hasStreamNotice = false,
                wasBackgroundedMs = 3_000L,
                sseSilenceMs = 1_000L,
            )
        )

        // With no new bytes during that visit, still verify the socket on resume.
        assertTrue(
            SessionHistoryController.shouldForceForegroundSyncOnResume(
                streamAlreadyLive = true,
                isOfflineOrStale = false,
                hasStreamNotice = false,
                wasBackgroundedMs = 3_000L,
                sseSilenceMs = 3_100L,
            )
        )

        // Silence beyond the read timeout forces catchup, even without background time.
        assertTrue(
            SessionHistoryController.shouldForceForegroundSyncOnResume(
                streamAlreadyLive = true,
                isOfflineOrStale = false,
                hasStreamNotice = false,
                wasBackgroundedMs = 0L,
                sseSilenceMs = 26_000L,
            )
        )

        // Closed stream, offline, or active notice always forces sync.
        assertTrue(
            SessionHistoryController.shouldForceForegroundSyncOnResume(
                streamAlreadyLive = false,
                isOfflineOrStale = false,
                hasStreamNotice = false,
                wasBackgroundedMs = 0L,
                sseSilenceMs = 0L,
            )
        )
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
}

class ChatStreamConnectionEvidenceTest {
    @org.junit.Test
    fun onlyFreshBytesInTheCurrentChatAndConnectionOutweighAFailedDirectoryRead() {
        val evidence = ChatStreamConnectionEvidence("codex:current", 5L, 10_000L)
        org.junit.Assert.assertTrue(evidence.isFresh("codex:current", 5L, 30_000L))
        org.junit.Assert.assertFalse(evidence.isFresh("codex:other", 5L, 30_000L))
        org.junit.Assert.assertFalse(evidence.isFresh("codex:current", 6L, 30_000L))
        org.junit.Assert.assertFalse(evidence.isFresh("codex:current", 5L, 36_000L))
    }
}
