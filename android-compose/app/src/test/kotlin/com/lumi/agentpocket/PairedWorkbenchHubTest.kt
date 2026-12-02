package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PairedWorkbenchHubTest {
    private val a = "eaf7181a-58b0-4b67-8fc7-5f6e854cd120"
    private val b = "eaf7181a-58b0-4b67-8fc7-5f6e854cd121"
    private val ready = HubAvailability(a, "local", HubPhase.Ready)

    @Test fun enableRequiresAConfirmedReadyReplyFromTheSameLedger() {
        val calls = mutableListOf<String>()
        val confirmed = confirmHubOnEndpoint(a, true, {
            calls.add("get")
            if (calls.size == 1) ready.copy(phase = HubPhase.Disabled) else ready
        }) { calls.add("enable:${it.gatewayId}:${it.mode}"); ready }
        assertEquals(listOf("get", "enable:$a:local", "get"), calls)
        assertTrue(confirmed!!.checked)
        val disabled = confirmHubOnEndpoint(a, true, { ready.copy(phase = HubPhase.Disabled) }, { ready })
        assertEquals(HubPhase.Unavailable, disabled!!.phase)
    }

    @Test fun autoFailoverAndExplicitEnableCannotClaimAnotherGateway() {
        listOf(false, true).forEach { enable ->
            assertNull(confirmHubOnEndpoint(a, enable, { ready.copy(gatewayId = b, phase = HubPhase.Disabled) }) {
                error("wrong pairing received an enable")
            })
        }
        var reads = 0
        assertNull(confirmHubOnEndpoint(a, true, {
            if (++reads == 1) ready.copy(phase = HubPhase.Disabled) else ready.copy(mode = "external")
        }, { ready }))
    }

    @Test fun unavailableEnableReceiptIsVisibleAndCanBeRetried() {
        var reads = 0
        val status = confirmHubOnEndpoint(a, true, {
            reads++
            ready.copy(phase = HubPhase.Disabled)
        }) { ready.copy(phase = HubPhase.Unavailable) }
        assertEquals(1, reads)
        assertEquals(HubPhase.Unavailable, status!!.phase)
        assertFalse(status.checked)
        assertFalse(status.busy)
    }

    @Test fun readyAndExternalDoNotTriggerMutationsOnReconnect() {
        listOf(ready, ready.copy(mode = "external")).forEach { status ->
            assertEquals(status, confirmHubOnEndpoint(a, true, { status }) { error("unexpected mutation") })
            assertEquals(status, confirmHubOnEndpoint(a, false, { status }) { error("unexpected mutation") })
        }
    }

    @Test fun disconnectedAndHiddenNeverShowTheGreenSwitch() {
        val cached = ready.copy(phase = HubPhase.Unavailable, cached = true)
        assertTrue(cached.visible)
        assertFalse(cached.checked)
        assertFalse(cached.copy(hidden = true).visible)
        assertFalse(ready.copy(hidden = true).checked)
        assertFalse(cached.copy(cached = false).visible)
    }

    @Test fun inconsistentOrUnidentifiedResponsesCannotEnableTheHub() {
        val payload = JSONObject().put("ok", true).put("gatewayId", a).put("mode", "local").put("status","ready").put("enabled",true)
        assertEquals(ready, parseHubStatus(payload))
        assertTrue(runCatching { parseHubStatus(payload.put("enabled",false)) }.isFailure)
        assertTrue(runCatching { parseHubStatus(payload.put("enabled",true).put("gatewayId","missing")) }.isFailure)
    }

    @Test fun sameGatewayCanHostIndependentLocalAndExternalCaches() {
        val ep = PocketHttp.Endpoint("http://127.0.0.1:8899", "lan")
        val local = WorkbenchTarget(a, "local", ep)
        assertEquals("local", local.defaultProject)
        val external = WorkbenchTarget(a, "external", ep)
        assertEquals("agent-pocket", external.defaultProject)
        assertNotEquals(local.cacheOwner, external.cacheOwner)
        assertNotEquals(local.cacheOwner, WorkbenchTarget(b,"local",ep).cacheOwner)
    }
}
