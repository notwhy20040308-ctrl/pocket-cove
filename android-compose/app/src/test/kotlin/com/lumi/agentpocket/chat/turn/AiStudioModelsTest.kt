package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioModelsTest {

    @Test
    fun parseTurnMetaHandlesNullAndEmptyGracefully() {
        val fromNull = parseTurnMeta(null)
        assertNull(fromNull.turnIndex)
        assertEquals("", fromNull.thoughts)
        assertFalse(fromNull.thoughtsStreaming)
        assertTrue(fromNull.actions.isEmpty())
        assertFalse(fromNull.hasThoughts)
        assertFalse(fromNull.hasAnyAction)

        val fromEmpty = parseTurnMeta(JSONObject())
        assertNull(fromEmpty.turnIndex)
        assertEquals("", fromEmpty.thoughts)
        assertFalse(fromEmpty.thoughtsStreaming)
        assertTrue(fromEmpty.actions.isEmpty())
    }

    @Test
    fun parseTurnMetaParsesCanonicalFieldsAndNormalizesActions() {
        val meta = JSONObject()
            .put("turnIndex", 0)
            .put("thoughts", "  Analyzing user prompt\nStep 2  ")
            .put("thoughtsStreaming", true)
            .put("actions", JSONArray().put(" Rerun ").put("DELETE").put("edit").put("rerun").put(""))

        val parsed = parseTurnMeta(meta)
        assertEquals(0, parsed.turnIndex)
        assertEquals("Analyzing user prompt\nStep 2", parsed.thoughts)
        assertTrue(parsed.thoughtsStreaming)
        assertTrue(parsed.hasThoughts)
        assertTrue(parsed.hasAnyAction)
        assertEquals(setOf("rerun", "delete", "edit"), parsed.actions)
        assertTrue(parsed.supports(AiStudioTurnAction.RERUN))
        assertTrue(parsed.supports(AiStudioTurnAction.DELETE))
        assertTrue(parsed.supports(AiStudioTurnAction.EDIT))
    }

    @Test
    fun parseTurnMetaHandlesNullLiteralsNegativeTurnIndexAndNestedFallback() {
        val metaWithNulls = JSONObject()
            .put("turnIndex", -1)
            .put("thoughts", JSONObject.NULL)
            .put("thoughtsStreaming", JSONObject.NULL)
            .put("actions", JSONArray().put(JSONObject.NULL).put("  "))

        val parsedNulls = parseTurnMeta(metaWithNulls)
        assertNull(parsedNulls.turnIndex)
        assertEquals("", parsedNulls.thoughts)
        assertFalse(parsedNulls.thoughtsStreaming)
        assertTrue(parsedNulls.actions.isEmpty())

        val nestedMeta = JSONObject().put(
            "aistudio",
            JSONObject()
                .put("turn_index", "4")
                .put("thoughts", "Nested thought")
                .put("thoughts_streaming", true)
                .put("actions", JSONArray().put("edit"))
        )
        val parsedNested = parseTurnMeta(nestedMeta)
        assertEquals(4, parsedNested.turnIndex)
        assertEquals("Nested thought", parsedNested.thoughts)
        assertTrue(parsedNested.thoughtsStreaming)
        assertEquals(setOf("edit"), parsedNested.actions)
    }

    @Test
    fun parseStudioConfigParsesFullCanonicalPayload() {
        val res = JSONObject()
            .put("ok", true)
            .put("sessionId", "aistudio:abc12345")
            .put("writable", true)
            .put("systemInstructions", "You are a concise literary translator.")
            .put("modelId", "gemini-2.5-pro")
            .put("availableModels", JSONArray().put("gemini-2.5-pro").put("gemini-2.5-flash").put("gemini-2.5-pro"))
            .put("thinkingLevel", "High")
            .put("thinkingLevels", JSONArray().put("Off").put("Low").put("Medium").put("High"))
            .put("temperature", 0.85)
            .put("topP", 0.9)
            .put("maxOutputLength", 16384)
            .put(
                "tools",
                JSONObject()
                    .put("structuredOutputs", true)
                    .put("codeExecution", true)
                    .put("functionCalling", false)
                    .put("googleSearch", true)
                    .put("googleMaps", false)
                    .put("urlContext", true)
            )

        val parsed = parseStudioConfig(res, "fallback-sid")
        assertEquals("aistudio:abc12345", parsed.sessionId)
        assertTrue(parsed.writable)
        assertEquals("You are a concise literary translator.", parsed.systemInstructions)
        assertEquals("gemini-2.5-pro", parsed.modelId)
        assertEquals(listOf("gemini-2.5-pro", "gemini-2.5-flash"), parsed.availableModels)
        assertEquals("High", parsed.thinkingLevel)
        assertEquals(listOf("Off", "Low", "Medium", "High"), parsed.thinkingLevels)
        assertEquals(0.85f, parsed.temperature!!, 0.0001f)
        assertEquals(0.9f, parsed.topP!!, 0.0001f)
        assertEquals(16384, parsed.maxOutputLength)
        assertEquals(
            AiStudioToolsConfig(
                structuredOutputs = true,
                codeExecution = true,
                functionCalling = false,
                googleSearch = true,
                googleMaps = false,
                urlContext = true
            ),
            parsed.tools
        )
    }

    @Test
    fun parseStudioConfigHandlesNestedWrapperDefaultsAndSnakeCaseTools() {
        val res = JSONObject()
            .put("ok", true)
            .put("writable", false)
            .put(
                "config",
                JSONObject()
                    .put("modelId", "gemini-2.5-flash")
                    .put(
                        "availableModels",
                        JSONArray()
                            .put(JSONObject().put("id", "gemini-2.5-flash"))
                            .put(JSONObject().put("name", "gemini-2.5-pro"))
                    )
                    .put("temperature", JSONObject.NULL)
                    .put("top_p", "0.75")
                    .put("max_output_length", JSONObject.NULL)
                    .put(
                        "tools",
                        JSONObject()
                            .put("google_search", true)
                            .put("url_context", true)
                            .put("google_maps", true)
                    )
            )

        val parsed = parseStudioConfig(res, "aistudio:fallback")
        assertEquals("aistudio:fallback", parsed.sessionId)
        assertFalse(parsed.writable)
        assertEquals("", parsed.systemInstructions)
        assertEquals("gemini-2.5-flash", parsed.modelId)
        assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), parsed.availableModels)
        assertNull(parsed.temperature)
        assertEquals(0.75f, parsed.topP!!, 0.0001f)
        assertNull(parsed.maxOutputLength)
        assertTrue(parsed.tools.googleSearch)
        assertTrue(parsed.tools.urlContext)
        assertTrue(parsed.tools.googleMaps)
        assertFalse(parsed.tools.codeExecution)
        assertFalse(parsed.tools.structuredOutputs)
        assertFalse(parsed.tools.functionCalling)
    }

    @Test
    fun buildStudioConfigPatchBodyEmitsMinimalDiff() {
        val base = AiStudioConfigState(
            sessionId = "aistudio:s1",
            writable = true,
            systemInstructions = "Initial prompt",
            modelId = "gemini-2.5-pro",
            availableModels = listOf("gemini-2.5-pro", "gemini-2.5-flash"),
            thinkingLevel = "Medium",
            thinkingLevels = listOf("Off", "Low", "Medium", "High"),
            temperature = 1.0f,
            topP = 0.95f,
            maxOutputLength = 8192,
            tools = AiStudioToolsConfig(googleSearch = false, codeExecution = true)
        )

        // Unchanged -> only operationId
        val unchangedPatch = buildStudioConfigPatchBody("op-0", base, base.copy(temperature = 1.0001f))
        assertEquals(1, unchangedPatch.length())
        assertEquals("op-0", unchangedPatch.getString("operationId"))
        assertFalse(hasStudioConfigChanges(base, base.copy(temperature = 1.0001f)))

        // Single systemInstructions change
        val sysOnly = base.copy(systemInstructions = "Updated prompt")
        val sysPatch = buildStudioConfigPatchBody("op-1", base, sysOnly)
        assertTrue(hasStudioConfigChanges(base, sysOnly))
        assertEquals(2, sysPatch.length())
        assertEquals("op-1", sysPatch.getString("operationId"))
        assertEquals("Updated prompt", sysPatch.getString("systemInstructions"))
        assertFalse(sysPatch.has("modelId"))
        assertFalse(sysPatch.has("tools"))

        // Partial tools + sampling + maxOutputLength update
        val multi = base.copy(
            modelId = "gemini-2.5-flash",
            thinkingLevel = "High",
            temperature = 0.7f,
            topP = 0.85f,
            maxOutputLength = 32768,
            tools = base.tools.copy(googleSearch = true, urlContext = true)
        )
        val multiPatch = buildStudioConfigPatchBody("op-2", base, multi)
        assertEquals("op-2", multiPatch.getString("operationId"))
        assertFalse(multiPatch.has("systemInstructions"))
        assertEquals("gemini-2.5-flash", multiPatch.getString("modelId"))
        assertEquals("High", multiPatch.getString("thinkingLevel"))
        assertEquals(0.7, multiPatch.getDouble("temperature"), 0.0001)
        assertEquals(0.85, multiPatch.getDouble("topP"), 0.0001)
        assertEquals(32768, multiPatch.getInt("maxOutputLength"))

        val toolsPatch = multiPatch.getJSONObject("tools")
        assertEquals(2, toolsPatch.length())
        assertTrue(toolsPatch.getBoolean("googleSearch"))
        assertTrue(toolsPatch.getBoolean("urlContext"))
        assertFalse(toolsPatch.has("codeExecution"))
        assertFalse(toolsPatch.has("googleMaps"))

        // Invalid/null numeric or blank model fields are omitted so gateway validator never 422s
        val invalidCleared = base.copy(
            modelId = "   ",
            thinkingLevel = "",
            temperature = null,
            topP = Float.NaN,
            maxOutputLength = 0
        )
        val safePatch = buildStudioConfigPatchBody("op-3", base, invalidCleared)
        assertEquals(1, safePatch.length())
        assertFalse(safePatch.has("modelId"))
        assertFalse(safePatch.has("thinkingLevel"))
        assertFalse(safePatch.has("temperature"))
        assertFalse(safePatch.has("topP"))
        assertFalse(safePatch.has("maxOutputLength"))
    }

    @Test
    fun buildTurnActionBodyCoversRerunDeleteAndEdit() {
        assertEquals("rerun", AiStudioTurnAction.RERUN.wireName)
        assertEquals("重 roll", AiStudioTurnAction.RERUN.label)
        assertEquals("delete", AiStudioTurnAction.DELETE.wireName)
        assertEquals("删除此轮", AiStudioTurnAction.DELETE.label)
        assertEquals("edit", AiStudioTurnAction.EDIT.wireName)
        assertEquals("原地改写", AiStudioTurnAction.EDIT.label)

        val rerunBody = buildTurnActionBody("op-rerun", AiStudioTurnAction.RERUN, 3)
        assertEquals("op-rerun", rerunBody.getString("operationId"))
        assertEquals("rerun", rerunBody.getString("action"))
        assertEquals(3, rerunBody.getInt("turnIndex"))
        assertFalse(rerunBody.has("text"))

        val deleteBody = buildTurnActionBody("op-del", AiStudioTurnAction.DELETE, 2)
        assertEquals("op-del", deleteBody.getString("operationId"))
        assertEquals("delete", deleteBody.getString("action"))
        assertEquals(2, deleteBody.getInt("turnIndex"))
        assertFalse(deleteBody.has("text"))

        val editBody = buildTurnActionBody("op-edit", AiStudioTurnAction.EDIT, 1, "Revised message text")
        assertEquals("op-edit", editBody.getString("operationId"))
        assertEquals("edit", editBody.getString("action"))
        assertEquals(1, editBody.getInt("turnIndex"))
        assertEquals("Revised message text", editBody.getString("text"))
    }
}
