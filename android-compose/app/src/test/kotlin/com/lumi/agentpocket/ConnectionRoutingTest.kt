package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class ConnectionRoutingTest {
    private val lan = "http://192.0.2.10:8899"
    private val relay = "https://relay.example.test"
    private val values = mutableMapOf(
        "net_mode" to "auto",
        "lan_base" to lan,
        "last_good_base" to relay,
        "last_good_channel" to "relay"
    )

    private fun prefer(probe: PocketHttp.LanHealthProbe): Boolean =
        PocketHttp.probeAndPreferFasterEndpoint(values, { key, default -> values[key] ?: default },
            { key, value -> values[key] = value }, probe)

    @Test
    fun healthyLanDisplacesRelayAndIsNotProbedAgainWhilePreferred() {
        assertTrue(prefer { endpoint ->
            assertEquals(lan, endpoint.baseUrl)
            assertEquals("lan", endpoint.channel)
            true
        })
        assertEquals(lan, values["last_good_base"])
        assertEquals("lan", values["last_good_channel"])
        assertFalse(prefer { fail("LAN already preferred"); false })
    }

    @Test
    fun failedLanProbePreservesTheWorkingRoute() {
        assertFalse(prefer { false })
        assertEquals(relay, values["last_good_base"])
        assertEquals("relay", values["last_good_channel"])
    }

    @Test
    fun manualModeIsNotProbedAndWinsIfChangedDuringProbe() {
        values["net_mode"] = "relay"
        assertFalse(prefer { fail("Manual mode must be respected"); false })
        values["net_mode"] = "auto"
        assertFalse(prefer {
            values["net_mode"] = "relay"
            true
        })
        assertEquals(relay, values["last_good_base"])
    }

    @Test
    fun changedLanAddressInvalidatesAnInFlightProbe() {
        assertFalse(prefer {
            values["lan_base"] = "http://192.168.8.2:8899"
            true
        })
        assertEquals(relay, values["last_good_base"])
    }

    @Test
    fun malformedDraftKeepsSavedRouteAndStillAppliesModeChanges() {
        val saved = ConnectionSettingsDraft("auto", "https://public.example.test", lan, "", "")
        val draft = saved.copy(mode = "lan", publicBase = "https://", lanBase = "http://", relayBase = relay)
        assertEquals(saved.copy(mode = "lan"), draft.accepted(saved))
        assertEquals("http://192.168.8.2:8899", saved.copy(lanBase = " http://192.168.8.2:8899/ ").accepted(saved).lanBase)
    }

    @Test
    fun healthyHomeLanDisplacesTailscaleEvenWhenLastGoodChannelWasLan() {
        val ts = "http://100.66.0.2:8899"
        val map = mutableMapOf(
            "net_mode" to "auto",
            "lan_base" to lan,
            "tailscale_base" to ts,
            "last_good_base" to ts,
            "last_good_channel" to "lan"
        )
        val promoted = PocketHttp.probeAndPreferFasterEndpoint(
            map,
            { k, d -> map[k] ?: d },
            { k, v -> map[k] = v }
        ) { ep ->
            assertEquals(lan, ep.baseUrl)
            assertEquals("lan", ep.channel)
            true
        }
        assertTrue("Home LAN must displace Tailscale even though both use channel='lan'", promoted)
        assertEquals(lan, map["last_good_base"])
        assertEquals("lan", map["last_good_channel"])
        assertFalse(
            "Once already on home LAN, probe should not re-run",
            PocketHttp.probeAndPreferFasterEndpoint(map, { k, d -> map[k] ?: d }, { k, v -> map[k] = v }) {
                fail("Should not re-probe when already on home LAN")
                false
            }
        )
    }
}
