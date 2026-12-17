package com.lumi.agentpocket.ext.aistudio

import android.content.Context
import android.content.ContextWrapper
import com.lumi.agentpocket.ui.contract.extension.ExtensionHostServices
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionKeyValueStore
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ServiceLoader

class AiStudioModelsAndCopyTest {

    @Test
    fun serviceLoaderDiscoversAiStudioFeatureExtension() {
        val discovered = ServiceLoader.load(PocketFeatureExtension::class.java).toList()
        val ext = discovered.firstOrNull { it.id == AiStudioFeatureExtension.EXTENSION_ID }
        assertNotNull("Expected AiStudioFeatureExtension via ServiceLoader", ext)
        val runtime = ext!!.createRuntime(fakeHost())
        assertEquals(1, runtime.chatPlatforms.size)
        assertEquals(1, runtime.roleIcons.size)

        val platform = runtime.chatPlatforms.single()
        assertEquals("aistudio", platform.platformId)
        assertTrue(platform.opensRemoteModelControls)
        assertFalse(platform.allowsAttachments)
        assertFalse(platform.showTelemetryTopStrip)
        assertTrue(platform.hideBucketsTabWhenUnsupported)
        assertEquals("studio-", platform.optimisticMessageIdSkipPrefix)
        assertTrue(platform.matchesSession("aistudio", null))
        assertTrue(platform.matchesSession("ai-studio", null))
        assertTrue(platform.matchesSession("gemini", null))
        assertTrue(platform.matchesSession(null, "aistudio:abc"))
        assertFalse(platform.matchesSession("codex", "codex:abc"))
        assertEquals(false, platform.shouldShowTelemetryStrip(listOf("telemetry"), false, false, false, false))
        assertEquals(true, platform.shouldShowTelemetryStrip(emptyList(), true, false, false, false))
        assertEquals(true, platform.shouldShowTelemetryStrip(emptyList(), false, true, false, false))
        assertEquals(true, platform.shouldShowTelemetryStrip(emptyList(), false, false, false, true))

        val icon = runtime.roleIcons.single()
        assertTrue(icon.matches("aistudio"))
        assertTrue(icon.matches("Gemini"))
        assertFalse(icon.matches("codex"))
    }

    @Test
    fun inspectMessageExtractsThoughtsForAssistantOnly() {
        val platform = AiStudioFeatureExtension().createRuntime(fakeHost()).chatPlatforms.single()
        val meta = JSONObject()
            .put("thoughts", "Step 1: analyze")
            .put("thoughtsStreaming", true)

        val assistant = platform.inspectMessage("assistant", null, meta, isUser = false)
        assertNotNull(assistant)
        assertEquals("Step 1: analyze", assistant!!.thoughts)
        assertTrue(assistant.thoughtsStreaming)

        assertNull(platform.inspectMessage("user", null, meta, isUser = true))
        assertNull(platform.inspectMessage("assistant", null, JSONObject(), isUser = false))
    }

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
                .put("actions", JSONArray().put("edit")),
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
                    .put("urlContext", true),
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
                urlContext = true,
            ),
            parsed.tools,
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
                            .put(JSONObject().put("name", "gemini-2.5-pro")),
                    )
                    .put("temperature", JSONObject.NULL)
                    .put("top_p", "0.75")
                    .put("max_output_length", JSONObject.NULL)
                    .put(
                        "tools",
                        JSONObject()
                            .put("google_search", true)
                            .put("url_context", true)
                            .put("google_maps", true),
                    ),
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
            tools = AiStudioToolsConfig(googleSearch = false, codeExecution = true),
        )

        val unchangedPatch = buildStudioConfigPatchBody("op-0", base, base.copy(temperature = 1.0001f))
        assertEquals(1, unchangedPatch.length())
        assertEquals("op-0", unchangedPatch.getString("operationId"))
        assertFalse(hasStudioConfigChanges(base, base.copy(temperature = 1.0001f)))

        val sysOnly = base.copy(systemInstructions = "Updated prompt")
        val sysPatch = buildStudioConfigPatchBody("op-1", base, sysOnly)
        assertTrue(hasStudioConfigChanges(base, sysOnly))
        assertEquals(2, sysPatch.length())
        assertEquals("op-1", sysPatch.getString("operationId"))
        assertEquals("Updated prompt", sysPatch.getString("systemInstructions"))
        assertFalse(sysPatch.has("modelId"))
        assertFalse(sysPatch.has("tools"))

        val multi = base.copy(
            modelId = "gemini-2.5-flash",
            thinkingLevel = "High",
            temperature = 0.7f,
            topP = 0.85f,
            maxOutputLength = 32768,
            tools = base.tools.copy(googleSearch = true, urlContext = true),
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

        val invalidCleared = base.copy(
            modelId = "   ",
            thinkingLevel = "",
            temperature = null,
            topP = Float.NaN,
            maxOutputLength = 0,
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

    @Test
    fun aiStudioUserFacingCopyAvoidsInternalPipelineJargon() {
        assertEquals("正在重新生成", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.RERUN))
        assertEquals("已删除该轮", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.DELETE))
        assertEquals("已更新内容", AiStudioCopy.turnActionSuccess(AiStudioTurnAction.EDIT))

        assertEquals("重新生成失败：网络超时", AiStudioCopy.turnActionFailed(AiStudioTurnAction.RERUN, "网络超时"))
        assertEquals("删除失败：无权限", AiStudioCopy.turnActionFailed(AiStudioTurnAction.DELETE, "无权限"))
        assertEquals("更新内容失败：连接断开", AiStudioCopy.turnActionFailed(AiStudioTurnAction.EDIT, "连接断开"))

        assertEquals("设置已保存", AiStudioCopy.CONFIG_SAVED)
        assertEquals("电脑端网页暂未在线，稍后再试", AiStudioCopy.OFFLINE_NOT_WRITABLE)
        assertEquals("暂无法读取页面设置：服务不可用", AiStudioCopy.fetchConfigFailed("服务不可用"))
        assertEquals("保存设置失败：超时", AiStudioCopy.saveConfigFailed("超时"))

        val allCopy = listOf(
            AiStudioCopy.OFFLINE_NOT_WRITABLE,
            AiStudioCopy.CONFIG_UNCHANGED,
            AiStudioCopy.CONFIG_SAVED,
            AiStudioCopy.INVALID_TURN,
            AiStudioCopy.EMPTY_EDIT_CONTENT,
            AiStudioCopy.fetchConfigFailed("err"),
            AiStudioCopy.saveConfigFailed("err"),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.RERUN),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.DELETE),
            AiStudioCopy.turnActionSuccess(AiStudioTurnAction.EDIT),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.RERUN, "err"),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.DELETE, "err"),
            AiStudioCopy.turnActionFailed(AiStudioTurnAction.EDIT, "err"),
        )
        val forbiddenTerms = listOf("下发", "桥接", "同步到 AI Studio", "标签页")
        for (copy in allCopy) {
            for (term in forbiddenTerms) {
                assertFalse("Copy '$copy' should not expose internal term '$term'", copy.contains(term))
            }
        }
    }

    private fun fakeHost(): ExtensionHostServices = object : ExtensionHostServices {
        override val appContext: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }
        override val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        override val kvStore: ExtensionKeyValueStore = object : ExtensionKeyValueStore {
            override val hostId: String = "test-host"
            override fun get(key: String, fallback: String): String = fallback
            override fun put(key: String, value: String) = Unit
        }
        override val http: ExtensionHttpClient = object : ExtensionHttpClient {
            override fun request(method: String, path: String, body: JSONObject?): JSONObject = JSONObject()
            override fun requestGuardedPost(path: String, body: JSONObject?, canWrite: () -> Boolean): JSONObject = JSONObject()
        }
        override fun showToast(message: String) = Unit
        override fun localizedString(resId: Int, vararg args: Any): String = ""
        override fun formatError(error: Throwable?, scene: String): String = error?.message.orEmpty()
        override fun notifySessionMutated(sessionId: String?) = Unit
        override fun registerDiagnosticRoute(pathPrefix: String, action: String, uiLabelRes: Int, networkLabelRes: Int) = Unit
    }
}
