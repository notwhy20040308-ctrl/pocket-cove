package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GatewayContractsTest {
    private val pc = "29540ac9-2fe1-4523-b739-d5da1a655fb7"
    private val otherPc = "287c5664-d52b-4e6d-abd3-7380a2cc9d35"

    @Test
    fun gatewayHeaderWinsAndHealthJsonFillsInMissingOrInvalidIdentity() {
        val health = JSONObject().put("gatewayId", otherPc)
        assertEquals(pc, PocketHttp.responseGatewayId(pc.uppercase(), health))
        assertEquals(otherPc, PocketHttp.responseGatewayId(null, health))
        assertEquals(otherPc, PocketHttp.responseGatewayId("null", health))
        assertEquals("", PocketHttp.responseGatewayId("node|invalid", JSONObject()))
    }

    @Test
    fun lanTailscaleAndRelayResumeSameSessionButAnotherGatewayOrLegacyRouteIsIsolated() {
        val cache = mutableMapOf<String, String>()
        val manager = ScopedSseCursorManager({ cache[it].orEmpty() }, { k, v -> cache[k] = v })
        fun scope(channel: String, base: String, gateway: String) =
            WorkbenchDirectoryController.buildConnectionScopeId(gateway, lastGoodChannel = channel, lastGoodBase = base)
        val session = "codex:123"
        val lan = scope("lan", "http://192.168.1.6", pc)
        var cursor = "event-1"
        manager.saveCursor(lan, "source", session, cursor)
        for ((channel, url) in listOf("lan" to "http://100.64.1.2", "relay" to "https://relay.example")) {
            val next = scope(channel, url, pc)
            val source = manager.loadLastSource(next, session)
            assertTrue(manager.canResumeOnGateway(lan, pc, cursor))
            assertEquals(cursor, manager.loadCursor(next, source, session))
            cursor += "-next"
            manager.saveCursor(next, source, session, cursor)
        }
        assertFalse(manager.canResumeOnGateway(lan, otherPc, cursor))
        assertEquals("", manager.loadCursor(scope("lan", "http://192.168.1.6", otherPc), "source", session))
        assertFalse(manager.canResumeOnGateway(lan, "", cursor))
        assertEquals(cursor, manager.loadCursor(lan, "source", session))
        assertNotEquals(scope("lan", "http://192.168.1.6", ""), scope("relay", "https://relay.example", ""))
    }

    @Test
    fun structuredProfilesOverrideOpaqueIdsAndContradictoryDisplayLabels() {
        val settings = SessionCapabilities.parseModelSettings(JSONObject("""
            {
              "current": {},
              "lastExecution": {"modelId":"gemini-4-neon","thinking":"high"},
              "options": [
                {"id":"native-a","label":"旧显示名 (Low)","baseModel":"Gemini 4 Neon","thinkingLevel":"high","thinkingLabel":"深度"},
                {"id":"native-b","label":"另一显示名","baseModel":"Gemini 4 Neon","thinkingLevel":"low","thinkingLabel":"快速"}
              ]
            }
        """))!!
        val family = SessionCapabilities.groupProfileOptions(settings.options).single()
        assertEquals("Gemini 4 Neon", family.familyLabel)
        assertEquals(listOf("native-b", "native-a"), family.variants.map { it.optionId })
        assertEquals(listOf("快速", "深度"), family.variants.map { it.effortLabel })
        assertEquals("native-a", SessionCapabilities.resolveActiveProfileOptionId(settings))
        assertEquals("Gemini 4 Neon · 深度", SessionCapabilities.formatModelSettingsBadge(settings))
    }

    @Test
    fun projectMetadataUsesStructuredIdentityAndHonorsExplicitNull() {
        val row = JSONObject().put("agent", "aistudio").put("preview", "模拟器里的小冰箱")
            .put("cwd", "D:/workspace/新项目")
        fun meta() = PocketModels.inferProjectMeta(row).toList()
        assertEquals(listOf("", UNASSIGNED_NAME), meta())
        row.put("project", JSONObject().put("id", "nested").put("name", "旧项目"))
        assertEquals(listOf("nested", "旧项目"), meta())
        row.put("projectId", "top").put("projectName", "新项目")
        assertEquals(listOf("top", "新项目"), meta())
        row.put("projectId", JSONObject.NULL)
        assertEquals(listOf("", UNASSIGNED_NAME), meta())
    }
}
