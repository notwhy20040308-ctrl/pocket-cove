package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DeviceIdentityTest {
    @Test
    fun explicitCodeTakesPrecedenceOverTheLegacyBadgeAfterReload() {
        val raw = """{"hosts":[{"id":"default","shortLabel":"司","shortCode":"w1","alias":"工位"}]}"""
        val entry = HostIndex.decode(HostIndex.decode(raw).encode()).activeEntry()
        assertEquals("W1", entry.displayShortBadge())
        assertEquals("工位", entry.displayTitle())
    }

    @Test
    fun legacyChineseBadgeSurvivesRenamingAndClearingWithoutBecomingAnAliasOrCode() {
        val raw = """{"hosts":[{"id":"local","gatewayId":"gw","slot":3,"shortLabel":"家"}]}"""
        val entry = HostIndex.decode(raw).activeEntry()
        assertEquals("", entry.shortCode)
        assertEquals("", entry.alias)
        assertEquals("家", entry.displayShortBadge())
        val edited = entry.withIdentity(" h1 ", " 家里 ")
        val restored = HostIndex.decode(HostIndex("local", listOf(edited)).encode()).activeEntry()
        assertEquals("H1", restored.shortCode)
        assertEquals("家里", restored.displayTitle())
        assertEquals(entry.copy(alias = "家里"), restored.withIdentity("", "家里"))
    }

    @Test
    fun legacyAsciiCodeCanBeClearedPermanently() {
        val entry = HostIndex.decode("""{"hosts":[{"id":"local","slot":3,"shortLabel":"w1"}]}""").activeEntry()
        assertEquals("W1", entry.shortCode)
        val cleared = entry.withIdentity("", "工位")
        val restored = HostIndex.decode(HostIndex("local", listOf(cleared)).encode()).activeEntry()
        assertEquals("", restored.shortCode)
        assertEquals("#3", restored.displayShortBadge())
    }

    @Test
    fun invalidInputNeverTurnsIntoATruncatedOrTranslatedCode() {
        val host = HostEntry("local", "工位")
        for (bad in listOf("w123456", "工位", "W-1", "Ｗ1")) {
            assertThrows(IllegalArgumentException::class.java) { host.withIdentity(bad, "新别名") }
        }
    }
}
