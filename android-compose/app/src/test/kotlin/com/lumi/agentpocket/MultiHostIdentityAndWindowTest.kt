package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MultiHostIdentityAndWindowTest {
    @Test
    fun threeLayerIdentityRoundTripsAndFormatsCompactSlotAndAlias() {
        val workId = UUID.randomUUID().toString()
        val home = HostEntry(
            hostId = HostIndex.DEFAULT,
            alias = "家里主力机",
            slotNumber = 1,
            shortLabel = "家",
            gatewayId = "gw-home-0001",
            liveWatch = false,
            hotWindowDays = 7,
            warmWindowDays = 21,
            online = true,
            lastRttMs = 14L,
            runningCount = 1,
            pendingCount = 0
        )
        val work = HostEntry(
            hostId = workId,
            alias = "公司开发机",
            slotNumber = 2,
            shortLabel = "",
            gatewayId = "gw-work-9999",
            liveWatch = true,
            hotWindowDays = 7,
            warmWindowDays = 21,
            online = true,
            lastRttMs = 42L,
            runningCount = 2,
            pendingCount = 1
        )
        val encoded = HostIndex(HostIndex.DEFAULT, listOf(home, work)).encode()
        val decoded = HostIndex.decode(encoded)

        assertEquals(2, decoded.hosts.size)
        assertEquals("家", decoded.hosts[0].displayShortBadge())
        assertEquals("家里主力机", decoded.hosts[0].displayTitle())
        assertEquals("gw-home-0001", decoded.hosts[0].displayUniqueId())
        assertEquals("#2", decoded.hosts[1].displayShortBadge())
        assertEquals("公司开发机", decoded.hosts[1].displayTitle())
        assertEquals(7, decoded.hosts[1].hotWindowDays)
        assertEquals(21, decoded.hosts[1].warmWindowDays)
        assertTrue(decoded.hosts[1].liveWatch)
        assertEquals(3, decoded.otherHostsAttentionCount())
        assertEquals(1, decoded.otherHostsPendingCount())
        assertEquals(workId, decoded.nextHostAfterActive()?.hostId)
        assertEquals(HostIndex.DEFAULT, decoded.select(workId).nextHostAfterActive()?.hostId)
    }

    @Test
    fun legacyHostIndexDecodeAssignsSequentialSlotsAndDefaultWindows() {
        val legacyRaw = """{"active":"default","hosts":[{"id":"default","alias":"","last":0,"online":false}]}"""
        val decoded = HostIndex.decode(legacyRaw)
        assertEquals(1, decoded.hosts.size)
        val entry = decoded.activeEntry()
        assertEquals(1, entry.slotNumber)
        assertEquals("#1", entry.displayShortBadge())
        assertEquals("PC #1", entry.displayTitle())
        assertEquals(7, entry.hotWindowDays)
        assertEquals(21, entry.warmWindowDays)
        assertNull(decoded.nextHostAfterActive())
        assertEquals("123456", HostEntry.sanitizeShortLabel("  123456789  "))
    }

    @Test
    fun pairingUriParsesRelayInviteAndGatewayIdForCompanyHost() {
        val uri = "agentpocket://pair?v=1&relay=https%3A%2F%2Frelay.example.com&invite=inv_abc123&gid=gw-corp-42&host=WorkPC&key=0123456789abcdef0123456789abcdef"
        val res = parseAgentPocketPairingUri(uri)
        assertTrue("Expected valid pairing payload, got $res", res is PairingParseResult.Valid)
        val payload = (res as PairingParseResult.Valid).payload
        assertEquals("https://relay.example.com", payload.relayBase)
        assertEquals("inv_abc123", payload.relayInvite)
        assertEquals("gw-corp-42", payload.gatewayId)
        assertEquals("WorkPC", payload.hostLabel)
        assertFalse(payload.appKey.isEmpty())
    }
}
