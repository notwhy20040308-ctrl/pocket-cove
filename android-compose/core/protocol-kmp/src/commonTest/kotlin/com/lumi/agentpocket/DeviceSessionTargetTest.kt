package com.lumi.agentpocket

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class DeviceSessionTargetTest {
    @Test
    fun sameSessionOnTwoGatewaysAndLocalPairingIdsStayDistinct() {
        val target = DeviceSessionTarget("work", "codex:same")
        assertNotEquals(DeviceSessionTarget("home", "codex:same"), target)
        assertEquals("phone-id", target.resolveHost(mapOf("a" to "home", "phone-id" to "work")))
        assertEquals("tablet-id", target.resolveHost(mapOf("tablet-id" to "work")))
        assertNull(target.resolveHost(mapOf("a" to "home")))
        assertNull(target.resolveHost(mapOf("a" to "work", "b" to "WORK")))
    }
}
