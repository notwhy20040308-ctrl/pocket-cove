package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceStatusModelTest {

    @Test
    fun gatewayOfflineNeverMasksAvailableSshFromPayload() {
        val payload = JSONObject(
            """
            {
              "observedAt": "2026-12-13T16:00:00.000Z",
              "network": {
                "state": "reachable",
                "route": "direct",
                "rttMs": 14,
                "address": "100.80.10.2",
                "observedAt": "2026-12-13T15:59:58.000Z"
              },
              "gateway": {
                "state": "offline",
                "version": "should-be-cleared",
                "gatewayId": "11111111-2222-4333-8444-555555555555",
                "observedAt": "2026-12-13T16:00:00.000Z"
              },
              "ssh": {
                "state": "granted",
                "available": true,
                "authorized": true,
                "observedAt": "2026-12-13T15:59:55.000Z"
              }
            }
            """.trimIndent(),
        )

        val status = MaintenanceStatusModel.fromJson(payload)

        assertEquals(NetworkLinkState.REACHABLE, status.network.state)
        assertEquals(NetworkRouteKind.DIRECT, status.network.route)
        assertEquals(14L, status.network.rttMs)
        assertEquals("100.80.10.2", status.network.address)

        assertEquals(GatewayServiceState.OFFLINE, status.gateway.state)
        assertEquals("", status.gateway.version)
        assertEquals("11111111-2222-4333-8444-555555555555", status.gateway.gatewayId)

        assertEquals(SshMaintenanceState.GRANTED, status.ssh.state)
        assertTrue(status.ssh.available)
        assertEquals(true, status.ssh.authorized)

        assertTrue(status.canMaintainViaSsh())
        assertFalse(status.canCollaborateViaGateway())
        assertTrue(status.sshAvailableWhileGatewayOffline())

        assertEquals(MaintenanceBadgeTone.LIVE, MaintenanceStatusModel.badgeToneFor(status.network.state))
        assertEquals(MaintenanceBadgeTone.DANGER, MaintenanceStatusModel.badgeToneFor(status.gateway.state))
        assertEquals(MaintenanceBadgeTone.LIVE, MaintenanceStatusModel.badgeToneFor(status.ssh.state))
    }

    @Test
    fun gatewayOnlineRemainsIndependentWhenSshIsStoppedMissingPendingOrUnavailable() {
        for ((wireState, expectedState, expectedTone) in listOf(
            Triple("stopped", SshMaintenanceState.STOPPED, MaintenanceBadgeTone.DANGER),
            Triple("missing", SshMaintenanceState.MISSING, MaintenanceBadgeTone.DANGER),
            Triple("unavailable", SshMaintenanceState.UNAVAILABLE, MaintenanceBadgeTone.DANGER),
            Triple("pending", SshMaintenanceState.PENDING, MaintenanceBadgeTone.WARN),
        )) {
            val payload = JSONObject(
                """
                {
                  "observedAt": "2026-12-13T16:05:00.000Z",
                  "network": { "state": "reachable", "route": "relay", "rttMs": 42 },
                  "gateway": { "state": "online", "version": "0.2.5", "gatewayId": "AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE" },
                  "ssh": { "state": "$wireState", "available": false }
                }
                """.trimIndent(),
            )

            val status = MaintenanceStatusModel.fromJson(payload)

            assertEquals(NetworkLinkState.REACHABLE, status.network.state)
            assertEquals(NetworkRouteKind.RELAY, status.network.route)
            assertEquals(42L, status.network.rttMs)

            assertEquals(GatewayServiceState.ONLINE, status.gateway.state)
            assertEquals("0.2.5", status.gateway.version)
            assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", status.gateway.gatewayId)

            assertEquals(expectedState, status.ssh.state)
            assertFalse(status.ssh.available)
            assertEquals(expectedTone, MaintenanceStatusModel.badgeToneFor(status.ssh.state))

            assertTrue(status.canCollaborateViaGateway())
            assertFalse(status.canMaintainViaSsh())
            assertFalse(status.sshAvailableWhileGatewayOffline())
        }
    }

    @Test
    fun deriveFromHostEntryNeverConflatesGatewayStateWithSshAvailability() {
        val nowMs = 1_765_641_600_000L
        val workHost = HostEntry(
            hostId = "host-work",
            alias = "Workstation",
            lastConnectedAt = nowMs - 30_000L,
            online = false,
            gatewayId = "11111111-2222-4333-8444-555555555555",
            lastRttMs = 18L,
        )

        // 1. Offline gateway with cached reachable tailnet + granted SSH keeps SSH available.
        val cachedSshReady = DeviceMaintenanceStatus(
            network = NetworkObservation(
                state = NetworkLinkState.REACHABLE,
                route = NetworkRouteKind.DIRECT,
                rttMs = 11L,
                address = "100.80.10.2",
                observedAtMs = nowMs - 15_000L,
            ),
            gateway = GatewayObservation(
                state = GatewayServiceState.OFFLINE,
                gatewayId = workHost.gatewayId,
                observedAtMs = nowMs - 10_000L,
            ),
            ssh = SshObservation(
                state = SshMaintenanceState.RUNNING,
                authorized = true,
                observedAtMs = nowMs - 12_000L,
            ),
            observedAtMs = nowMs - 10_000L,
        )
        val offlineDerived = MaintenanceStatusModel.deriveFromHostEntry(
            entry = workHost,
            online = false,
            rttMs = -1L,
            channelHint = "tailscale",
            cached = cachedSshReady,
            nowMs = nowMs,
        )
        assertEquals(GatewayServiceState.OFFLINE, offlineDerived.gateway.state)
        assertEquals(NetworkLinkState.REACHABLE, offlineDerived.network.state)
        assertEquals(SshMaintenanceState.RUNNING, offlineDerived.ssh.state)
        assertTrue(offlineDerived.ssh.available)
        assertTrue(offlineDerived.sshAvailableWhileGatewayOffline())

        // 2. Online gateway without SSH observation must leave SSH UNKNOWN (never fabricated as available).
        val onlineWithoutSsh = MaintenanceStatusModel.deriveFromHostEntry(
            entry = workHost,
            online = true,
            rttMs = 16L,
            channelHint = "lan",
            cached = null,
            nowMs = nowMs,
        )
        assertEquals(GatewayServiceState.ONLINE, onlineWithoutSsh.gateway.state)
        assertEquals(NetworkLinkState.REACHABLE, onlineWithoutSsh.network.state)
        assertEquals(NetworkRouteKind.DIRECT, onlineWithoutSsh.network.route)
        assertEquals(16L, onlineWithoutSsh.network.rttMs)
        assertEquals(SshMaintenanceState.UNKNOWN, onlineWithoutSsh.ssh.state)
        assertFalse(onlineWithoutSsh.ssh.available)
        assertEquals(0L, onlineWithoutSsh.ssh.observedAtMs)

        // 3. Offline gateway without cached network observation leaves network UNKNOWN rather than guessing OFFLINE.
        val offlineWithoutCache = MaintenanceStatusModel.deriveFromHostEntry(
            entry = workHost,
            online = false,
            rttMs = -1L,
            channelHint = "tailscale",
            cached = null,
            nowMs = nowMs,
        )
        assertEquals(GatewayServiceState.OFFLINE, offlineWithoutCache.gateway.state)
        assertEquals(NetworkLinkState.UNKNOWN, offlineWithoutCache.network.state)
        assertEquals(SshMaintenanceState.UNKNOWN, offlineWithoutCache.ssh.state)
        assertNull(offlineWithoutCache.network.rttMs)
    }

    @Test
    fun independentMergePreservesOtherDimensionsAndTheirTimestamps() {
        val base = DeviceMaintenanceStatus(
            network = NetworkObservation(NetworkLinkState.REACHABLE, NetworkRouteKind.DIRECT, 9L, "100.80.0.2", 1_000L),
            gateway = GatewayObservation(GatewayServiceState.ONLINE, "0.2.0", "gw-1", 2_000L),
            ssh = SshObservation(SshMaintenanceState.GRANTED, true, 1_500L),
            observedAtMs = 2_000L,
        )

        val afterGwDrop = MaintenanceStatusModel.mergeIndependent(
            base = base,
            gateway = GatewayObservation(GatewayServiceState.OFFLINE, "", "gw-1", 3_000L),
        )
        assertEquals(GatewayServiceState.OFFLINE, afterGwDrop.gateway.state)
        assertEquals(3_000L, afterGwDrop.gateway.observedAtMs)
        assertEquals(NetworkLinkState.REACHABLE, afterGwDrop.network.state)
        assertEquals(1_000L, afterGwDrop.network.observedAtMs)
        assertEquals(SshMaintenanceState.GRANTED, afterGwDrop.ssh.state)
        assertEquals(1_500L, afterGwDrop.ssh.observedAtMs)
        assertEquals(3_000L, afterGwDrop.observedAtMs)

        val afterSshStop = MaintenanceStatusModel.mergeIndependent(
            base = base,
            ssh = SshObservation(SshMaintenanceState.STOPPED, true, 4_000L),
        )
        assertEquals(GatewayServiceState.ONLINE, afterSshStop.gateway.state)
        assertEquals(2_000L, afterSshStop.gateway.observedAtMs)
        assertEquals(SshMaintenanceState.STOPPED, afterSshStop.ssh.state)
        assertFalse(afterSshStop.ssh.available)
        assertEquals(4_000L, afterSshStop.ssh.observedAtMs)
    }

    @Test
    fun unknownMalformedPayloadsAndStaleTimestampsAreHandledHonestly() {
        assertNull(MaintenanceStatusModel.fromJsonString(null))
        assertNull(MaintenanceStatusModel.fromJsonString("   "))
        assertNull(MaintenanceStatusModel.fromJsonString("{not valid json"))

        val empty = MaintenanceStatusModel.fromJson(null)
        assertEquals(NetworkLinkState.UNKNOWN, empty.network.state)
        assertEquals(GatewayServiceState.UNKNOWN, empty.gateway.state)
        assertEquals(SshMaintenanceState.UNKNOWN, empty.ssh.state)
        assertEquals(0L, empty.latestObservedAtMs())
        assertFalse(empty.isStale(nowMs = 1_765_641_600_000L))
        assertEquals(ObservationFreshness.NotObserved, MaintenanceStatusModel.freshnessBucket(0L, 1_765_641_600_000L))

        val offlineNetWithGrant = MaintenanceStatusModel.fromJson(
            JSONObject(
                """
                {
                  "observedAt": "2026-12-13T16:00:00.000Z",
                  "network": { "state": "offline", "rttMs": 25, "observedAt": "2026-12-13T15:50:00.000Z" },
                  "gateway": { "state": "offline", "observedAt": "2026-12-13T16:00:00.000Z" },
                  "ssh": { "state": "granted", "observedAt": "2026-12-13T15:52:00.000Z" }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(NetworkLinkState.OFFLINE, offlineNetWithGrant.network.state)
        assertNull(offlineNetWithGrant.network.rttMs)
        assertEquals(SshMaintenanceState.GRANTED, offlineNetWithGrant.ssh.state)
        assertTrue(offlineNetWithGrant.ssh.available)
        assertFalse(offlineNetWithGrant.canMaintainViaSsh())

        val gwTs = offlineNetWithGrant.gateway.observedAtMs
        assertTrue(offlineNetWithGrant.isDimensionStale(offlineNetWithGrant.network.observedAtMs, nowMs = gwTs))
        assertFalse(offlineNetWithGrant.isDimensionStale(gwTs, nowMs = gwTs + 30_000L))
        assertFalse(offlineNetWithGrant.isStale(nowMs = gwTs + 60_000L))
        assertTrue(offlineNetWithGrant.isStale(nowMs = gwTs + MaintenanceStatusModel.DEFAULT_STALE_THRESHOLD_MS))

        assertEquals(ObservationFreshness.JustNow, MaintenanceStatusModel.freshnessBucket(gwTs, gwTs + 4_000L))
        assertEquals(ObservationFreshness.SecondsAgo(45L), MaintenanceStatusModel.freshnessBucket(gwTs, gwTs + 45_000L))
        assertEquals(ObservationFreshness.MinutesAgo(3L), MaintenanceStatusModel.freshnessBucket(gwTs, gwTs + 185_000L))
        assertEquals(
            ObservationFreshness.HoursAgo(2L),
            MaintenanceStatusModel.freshnessBucket(gwTs, gwTs + 7_200_000L, staleThresholdMs = 86_400_000L),
        )
        assertEquals(
            ObservationFreshness.Stale,
            MaintenanceStatusModel.freshnessBucket(gwTs, gwTs + MaintenanceStatusModel.DEFAULT_STALE_THRESHOLD_MS),
        )
    }
}
