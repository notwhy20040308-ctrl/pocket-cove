package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FridgePayloadAndSyncContractTest {

    @Test
    fun discardWithOmittedQuantityUsesFullRemainingQuantity() {
        val item = JSONObject()
            .put("id", "item-1")
            .put("name", "香菜")
            .put("quantity", "2")
            .put("unit", "把")
            .put("location", "冷藏")

        val draft = AgentPocketViewModel.FridgeEntryDraft(
            name = "香菜",
            quantity = "",
            unit = "把",
            location = "冷藏",
            note = "放烂了"
        )
        val payload = FridgePayloadBuilder.buildCommandPayload("discard", item, draft)
        assertEquals("2", payload.getString("quantity"))
        assertEquals("把", payload.getString("unit"))
        assertEquals("放烂了", payload.getString("note"))
    }

    @Test
    fun discardRejectsZeroOrNegativeQuantity() {
        val item = JSONObject().put("id", "item-2").put("quantity", "0").put("unit", "个")
        val emptyDraft = AgentPocketViewModel.FridgeEntryDraft("苹果", "", "个", "冷藏", "")
        try {
            FridgePayloadBuilder.buildCommandPayload("discard", item, emptyDraft)
            fail("Expected zero remaining quantity to fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("余量为零"))
        }

        val negDraft = AgentPocketViewModel.FridgeEntryDraft("苹果", "-1", "个", "冷藏", "")
        try {
            FridgePayloadBuilder.buildCommandPayload("discard", item, negDraft)
            fail("Expected negative discard quantity to fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("大于 0"))
        }
    }

    @Test
    fun purchaseApproxNormalizesUnitTagsAndAliases() {
        val draft = AgentPocketViewModel.FridgeEntryDraft(
            name = "大葱",
            quantity = "",
            unit = "",
            location = "冷藏",
            note = "买菜顺带",
            quantityMode = "approx",
            quantityLabel = "若干",
            packSpec = "",
            category = "蔬菜",
            color = "Mint",
            tags = listOf("常备", " 常备 ", "", "临期"),
            aliases = listOf("葱", "葱")
        )
        val payload = FridgePayloadBuilder.buildCommandPayload("purchase", null, draft)
        assertEquals("approx", payload.getString("quantity_mode"))
        assertEquals("若干", payload.getString("quantity_label"))
        assertEquals("份", payload.getString("unit"))
        assertEquals("mint", payload.getString("color"))
        assertEquals(2, payload.getJSONArray("tags").length())
        assertEquals(1, payload.getJSONArray("aliases").length())
    }

    @Test
    fun wishAddAllowsNullQuantityUnitAndLocation() {
        val draft = AgentPocketViewModel.FridgeEntryDraft(
            name = "牛排",
            quantity = "",
            unit = "",
            location = "位置待定",
            note = "周末买"
        )
        val payload = FridgePayloadBuilder.buildCommandPayload("wish_add", null, draft)
        assertEquals("牛排", payload.getString("name"))
        assertTrue(payload.isNull("quantity"))
        assertTrue(payload.isNull("unit"))
        assertTrue(payload.isNull("location"))
        assertFalse(payload.has("tags"))
    }

    @Test
    fun fridgeContractRequiresVersionAtLeast020() {
        FridgeSyncClient.requireFridgeContract(JSONObject().put("version", "0.2.0"))
        FridgeSyncClient.requireFridgeContract(JSONObject().put("version", "0.3.2"))
        FridgeSyncClient.requireFridgeContract(JSONObject().put("version", "1.0.0"))
        try {
            FridgeSyncClient.requireFridgeContract(JSONObject().put("version", "0.1.9"))
            fail("Expected 0.1.9 to be rejected")
        } catch (e: Exception) {
            assertTrue(e.message.orEmpty().contains("0.2.0"))
        }
    }

    @Test
    fun attachmentIdExtractionAndUrlCleaning() {
        assertEquals("att_abc-123", PocketAttachmentClient.extractAttachmentId("att_abc-123"))
        assertEquals(
            "att_abc-123",
            PocketAttachmentClient.extractAttachmentId("https://example.test/api/attachments/att_abc-123?thumb=1")
        )
        assertNull(PocketAttachmentClient.extractAttachmentId("../etc/passwd"))
        assertEquals("http://192.168.1.6:8899", PocketHttp.cleanUrl("  http://192.168.1.6:8899/// "))
        assertEquals("", PocketHttp.cleanUrl("https://YOUR_SUBDOMAIN.duckdns.org"))
        assertEquals("fridge", PocketHttp.diagnosticAction("/api/ext/fridge/v1/snapshot"))
        assertEquals("update", PocketHttp.diagnosticAction("/api/app/updates/current"))
    }
}
