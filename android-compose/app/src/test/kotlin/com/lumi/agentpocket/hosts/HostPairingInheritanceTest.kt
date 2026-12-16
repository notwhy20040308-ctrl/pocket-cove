package com.lumi.agentpocket

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostPairingInheritanceTest {

    private val home = HostEntry(
        hostId = HostIndex.DEFAULT,
        alias = "Home PC",
        slotNumber = 1,
        shortCode = "H1",
        gatewayId = "aaaaaaaa-1111-4222-8333-444444444444",
    )
    private val work = HostEntry(
        hostId = "22222222-2222-4222-8222-222222222222",
        alias = "Workstation",
        slotNumber = 2,
        shortCode = "W1",
        gatewayId = "11111111-2222-4333-8444-555555555555",
    )
    private val index = HostIndex(active = home.hostId, hosts = listOf(home, work))

    private val snapshots = mapOf(
        home.hostId to HostConnectionSnapshot(
            appKey = "home_key_1234567890abcdef",
            lanBase = "http://10.0.0.10:8899",
            tailscaleBase = "https://home.tail.ts.net",
        ),
        work.hostId to HostConnectionSnapshot(
            appKey = "work_key_1234567890abcdef",
            lanBase = "http://10.0.0.20:8899",
            tailscaleBase = "http://100.64.12.34:8899",
        ),
    )

    @Test
    fun rescanWithGatewayIdInheritsExistingHostEvenWhenIpAndKeyBothChanged() {
        val payload = AgentPocketPairingPayload(
            lanBase = "http://10.0.9.99:8899",
            tailscaleUrl = "http://100.64.12.34:8899",
            appKey = "rotated_work_key_99999999",
            gatewayId = "11111111-2222-4333-8444-555555555555".uppercase(),
        )
        val matched = index.resolvePairingTarget(payload) { snapshots.getValue(it.hostId) }
        assertEquals(work, matched)
    }

    @Test
    fun rescanWithoutGatewayIdStillInheritsConnectedHostWhenAppKeyMatchesAcrossNewIp() {
        // Exact ISS-426 repro: existing Workstation already has a non-blank gatewayId,
        // old QR omits gid=, and LAN IP changed from previous record.
        val payload = AgentPocketPairingPayload(
            lanBase = "http://10.88.1.55:8899",
            appKey = "work_key_1234567890abcdef",
            gatewayId = "",
        )
        val matched = index.resolvePairingTarget(payload) { snapshots.getValue(it.hostId) }
        assertEquals(work, matched)
    }

    @Test
    fun rescanWithoutGatewayIdAfterKeyRotationStillInheritsHostMatchingEndpoint() {
        val payload = AgentPocketPairingPayload(
            lanBase = "http://10.0.0.20:8899/",
            appKey = "brand_new_rotated_key_1234",
            gatewayId = "",
        )
        val matched = index.resolvePairingTarget(payload) { snapshots.getValue(it.hostId) }
        assertEquals(work, matched)
    }

    @Test
    fun differentGatewayIdNeverOverwritesExistingHostOnRecycledLanIp() {
        val payload = AgentPocketPairingPayload(
            lanBase = "http://10.0.0.20:8899",
            appKey = "third_pc_key_1234567890ab",
            gatewayId = "bbbbbbbb-2222-4333-8444-555555555555",
        )
        val matched = index.resolvePairingTarget(payload) { snapshots.getValue(it.hostId) }
        assertNull(matched)
    }

    @Test
    fun loopbackUrlWithoutGatewayIdAndDifferentKeyNeverFalseMatches() {
        val localSnap = snapshots + (
            work.hostId to HostConnectionSnapshot(
                appKey = "work_key_1234567890abcdef",
                lanBase = "http://127.0.0.1:8899",
            )
            )
        val payload = AgentPocketPairingPayload(
            lanBase = "http://127.0.0.1:8899",
            appKey = "other_pc_key_1234567890ab",
            gatewayId = "",
        )
        assertNull(index.resolvePairingTarget(payload) { localSnap.getValue(it.hostId) })
    }

    @Test
    fun existingDuplicateGatewayIdSelectsDeterministicHostInsteadOfCreatingAnotherDuplicate() {
        val dupWork = work.copy(
            hostId = "33333333-3333-4333-8333-333333333333",
            alias = "",
            shortCode = "",
            slotNumber = 4,
        )
        val duplicated = HostIndex(active = home.hostId, hosts = listOf(home, work, dupWork))
        assertEquals(work, duplicated.pairingMatch(work.gatewayId) { false })

        val activeDup = duplicated.copy(active = dupWork.hostId)
        assertEquals(dupWork, activeDup.pairingMatch(work.gatewayId) { false })
    }

    @Test
    fun probeGatewayIdForPairingDiscoversLiveGatewayIdAndRejectsWrongService() {
        val expectedKey = "probe_key_1234567890abcdef"
        val expectedGid = "11111111-2222-4333-8444-555555555555"

        val validServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        validServer.createContext("/api/health") { ex ->
            val key = ex.requestHeaders.getFirst("X-Pocket-App-Key").orEmpty()
            val body = if (key == expectedKey) {
                """{"ok":true,"app":"agent-pocket-gateway","version":"0.1.0-test","gatewayId":"$expectedGid"}"""
            } else {
                """{"ok":false,"error":"AUTH_REQUIRED"}"""
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.responseHeaders.add("X-Pocket-Gateway-Id", expectedGid)
            ex.sendResponseHeaders(if (key == expectedKey) 200 else 401, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        validServer.start()

        val decoyServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        decoyServer.createContext("/api/health") { ex ->
            val bytes = """{"ok":true,"app":"other-service","gatewayId":"aaaaaaaa-1111-4222-8333-444444444444"}"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        decoyServer.start()

        try {
            val validUrl = "http://127.0.0.1:${validServer.address.port}"
            val decoyUrl = "http://127.0.0.1:${decoyServer.address.port}"

            // Wrong appKey must not trust unauthenticated response
            assertEquals("", PocketHttp.probeGatewayIdForPairing(null, "wrong_key_12345678", listOf(validUrl)))
            // Decoy service must be ignored and fall through to real gateway
            assertEquals(expectedGid, PocketHttp.probeGatewayIdForPairing(null, expectedKey, listOf(decoyUrl, validUrl)))
            // Only decoy service returns empty string
            assertEquals("", PocketHttp.probeGatewayIdForPairing(null, expectedKey, listOf(decoyUrl)))
        } finally {
            validServer.stop(0)
            decoyServer.stop(0)
        }
    }
}
