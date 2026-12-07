package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryConnectionTest {
    private val current = PocketModels.ConnectionMeta().apply { via = "lan" }
    private val cached = PocketModels.ConnectionMeta().apply {
        online = false
        stale = true
        via = "relay_cache"
    }

    @Test
    fun cachedDirectoryDoesNotOverrideLiveChat() {
        assertSame(current, resolveDirectoryConnection(cached, current, true, null))
    }

    @Test
    fun healthyGatewayKeepsConnectionAvailableWhenDirectoryTimesOut() {
        val health = PocketHttp.PingResult(true, "relay", "relay", "", 25L, ".191", "")
        val resolved = resolveDirectoryConnection(cached, current, false, health)
        assertTrue(resolved.online)
        assertFalse(resolved.stale)
    }

    @Test
    fun bothReadsFailingWithoutStreamEvidenceStillReportsOffline() {
        val health = PocketHttp.PingResult(false, "lan", "lan", "", -1L, "", "timeout")
        assertSame(cached, resolveDirectoryConnection(cached, current, false, health))
    }

    @Test
    fun offlineConnectionWithFreshSseStillRunsHealthProbeAndRecoversOnline() {
        val offlineCurrent = PocketModels.ConnectionMeta().apply {
            online = false
            stale = true
            via = "lan"
        }
        assertTrue(shouldRunDirectoryHealthProbe(needsHealthRead = true, current = offlineCurrent, hasFreshChatStream = true))
        assertFalse(shouldRunDirectoryHealthProbe(needsHealthRead = true, current = current, hasFreshChatStream = true))

        val recoveredFromSse = resolveDirectoryConnection(cached, offlineCurrent, liveChat = true, health = null)
        assertTrue(recoveredFromSse.online)
        assertFalse(recoveredFromSse.stale)
    }

    @Test
    fun idleStatusClearsStaleSteerTurnIdAndRoutesViaNewTurnQueue() {
        val modes = WorkbenchModels.SendModesSnapshot(
            wait = WorkbenchModels.SendModeState("queue", supported = true, available = true),
            immediate = WorkbenchModels.SendModeState("steer", supported = true, available = true, expectedTurnId = "old")
        )
        val controls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("send", "steer"), writable = true, online = true,
            chatStatus = "idle", currentTurnId = "old", sendModes = modes
        )
        assertTrue(controls.canQueue)
        assertTrue(controls.canSteer)
        assertTrue(controls.immediateStartsNewTurn)
        assertEquals("", controls.expectedTurnId)
        assertEquals("queue", resolveEffectiveSendWirePayload("steer", controls, modes).wireMode)
    }
}
