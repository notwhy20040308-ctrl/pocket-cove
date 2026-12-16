package com.lumi.agentpocket

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class DeviceSessionTargetTest {
    @Test
    fun qualifiedReferencesKeepNativeCaseAndNeverUseAnAliasAsAnId() {
        val id = "ac67927e-6266-46d4-a839-c742f9b63a47"
        val target = DeviceSessionTarget(id, "codex:Known.Id")
        val key = "gateway/$id/codex:Known.Id"
        assertEquals(target, DeviceReference.parse("gateway/${id.uppercase()}/CoDeX:Known.Id"))
        assertEquals("conversation://$key", DeviceReference.href(target))
        for (invalid in listOf(key.replace(id, "W1"), key + "/other", key + "?q", key.replace("Known.Id", ".."))) {
            assertNull(DeviceReference.parse(invalid))
        }
        assertEquals("W1", DeviceReference.shortCode("w1"))
        assertNull(DeviceReference.shortCode("工位"))
        assertNull(DeviceReference.shortCode("ab-1"))
    }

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
