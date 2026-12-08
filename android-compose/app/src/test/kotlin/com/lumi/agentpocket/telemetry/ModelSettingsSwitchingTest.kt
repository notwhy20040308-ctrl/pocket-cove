package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral regression tests for switching models and thinking effort tiers across
 * profile-based platforms (Antigravity) and separate model+thinking platforms (Codex, Lumi).
 */
class ModelSettingsSwitchingTest {

    private fun antigravitySettings(
        currentModelId: String? = null,
        lastExecModel: String = "gemini-4-neon",
        lastExecThinking: String = "high",
        revision: String = "rev-ag-1"
    ): SessionCapabilities.ModelSettingsState {
        val currentJson = if (currentModelId == null) "null" else "\"$currentModelId\""
        val json = JSONObject(
            """
            {
              "schemaVersion": 1,
              "ok": true,
              "sessionId": "antigravity:session-1",
              "scope": "gateway",
              "effective": "next_gateway_turn",
              "current": { "modelId": $currentJson, "thinking": null },
              "revision": "$revision",
              "availability": "available",
              "writable": true,
              "controls": { "model": "select", "thinking": "profile" },
              "lastExecution": {
                "modelId": "$lastExecModel",
                "thinking": "$lastExecThinking",
                "observedAt": "2026-12-08T08:21:31Z"
              },
              "options": [
                { "id": "__native_default__", "label": "沿用反重力默认", "thinking": [], "baseModel": "沿用反重力默认" },
                { "id": "gemini-4-neon-high", "label": "Gemini 4 Neon (High)", "thinking": [], "baseModel": "Gemini 4 Neon", "thinkingLevel": "high", "thinkingLabel": "高" },
                { "id": "gemini-4-neon-xhigh", "label": "Gemini 4 Neon (XHigh)", "thinking": [], "baseModel": "Gemini 4 Neon", "thinkingLevel": "xhigh", "thinkingLabel": "极高" },
                { "id": "gemini-4-neon-medium", "label": "Gemini 4 Neon (Medium)", "thinking": [], "baseModel": "Gemini 4 Neon", "thinkingLevel": "medium", "thinkingLabel": "中" },
                { "id": "gemini-4-neon-low", "label": "Gemini 4 Neon (Low)", "thinking": [], "baseModel": "Gemini 4 Neon", "thinkingLevel": "low", "thinkingLabel": "低" },
                { "id": "claude-opus-5-5-low", "label": "Claude Opus 5.5 (Low)", "thinking": [], "baseModel": "Claude Opus 5.5", "thinkingLevel": "low", "thinkingLabel": "低" },
                { "id": "claude-opus-5-5-high", "label": "Claude Opus 5.5 (High)", "thinking": [], "baseModel": "Claude Opus 5.5", "thinkingLevel": "high", "thinkingLabel": "高" }
              ]
            }
            """.trimIndent()
        )
        return SessionCapabilities.parseModelSettings(json, "antigravity:session-1")!!
    }

    private fun codexSettings(
        currentModelId: String = "gpt-6.2-sol",
        currentThinking: String = "high",
        revision: String = "rev-cx-1"
    ): SessionCapabilities.ModelSettingsState {
        val json = JSONObject(
            """
            {
              "schemaVersion": 1,
              "ok": true,
              "sessionId": "codex:session-1",
              "scope": "session",
              "effective": "native",
              "current": { "modelId": "$currentModelId", "thinking": "$currentThinking" },
              "revision": "$revision",
              "availability": "available",
              "writable": true,
              "controls": { "model": "select", "thinking": "select" },
              "options": [
                {
                  "id": "gpt-6.2-sol",
                  "label": "GPT-6.2-Sol",
                  "defaultThinking": "high",
                  "thinking": [
                    { "value": "low", "label": "低" },
                    { "value": "medium", "label": "中" },
                    { "value": "high", "label": "高" },
                    { "value": "xhigh", "label": "极高" }
                  ]
                },
                {
                  "id": "gpt-6.1-mini",
                  "label": "GPT-6.1-Mini",
                  "defaultThinking": "medium",
                  "thinking": [
                    { "value": "low", "label": "低" },
                    { "value": "medium", "label": "中" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        return SessionCapabilities.parseModelSettings(json, "codex:session-1")!!
    }

    @Test
    fun antigravity_groupsAllThinkingTiersInAscendingOrder_andResolvesDraftWhenDefault() {
        val ms = antigravitySettings(currentModelId = null, lastExecModel = "gemini-4-neon", lastExecThinking = "high")
        val families = SessionCapabilities.groupProfileOptions(ms.options)
        val neon = families.first { it.familyLabel == "Gemini 4 Neon" }
        assertEquals(
            listOf("gemini-4-neon-low", "gemini-4-neon-medium", "gemini-4-neon-high", "gemini-4-neon-xhigh"),
            neon.variants.map { it.optionId }
        )
        assertEquals(listOf("低", "中", "高", "极高"), neon.variants.map { it.effortLabel })

        // Even when currentModelId is null (__native_default__), both sheets resolve the active family & tier
        // from lastExecution AND keep draftThinking blank so profile-mode PATCH never gets polluted.
        val (draftModelId, draftThinking) = SessionCapabilities.resolveDraftModelSelection(ms)
        assertEquals("gemini-4-neon-high", draftModelId)
        assertEquals("", draftThinking)
    }

    @Test
    fun antigravity_patchBodyAlwaysIncludesModelIdAndNeverSendsThinkingAcrossTiers() {
        val ms = antigravitySettings(currentModelId = "gemini-4-neon-high", revision = "rev-ag-2")

        // Switch High -> XHigh -> Medium -> Low -> Claude Opus High -> __native_default__
        for (targetId in listOf(
            "gemini-4-neon-xhigh",
            "gemini-4-neon-medium",
            "gemini-4-neon-low",
            "claude-opus-5-5-high",
            "__native_default__"
        )) {
            val body = SessionCapabilities.buildModelSettingsPatchBody(
                ms = ms,
                modelId = targetId,
                thinking = "",
                baseRevision = "rev-ag-2",
                baseModelId = "gemini-4-neon-high",
                baseThinking = ""
            )
            assertEquals("rev-ag-2", body.getString("revision"))
            assertEquals(targetId, body.getString("modelId"))
            assertFalse("profile-mode PATCH must not include thinking key", body.has("thinking"))
        }

        // Regression guard: re-applying same profile ID even if caller passed non-empty thinking
        // must still include modelId (never emit empty {"revision": "..."} 422 payload).
        val sameIdBody = SessionCapabilities.buildModelSettingsPatchBody(
            ms = ms,
            modelId = "gemini-4-neon-high",
            thinking = "high",
            baseRevision = "rev-ag-2",
            baseModelId = "gemini-4-neon-high",
            baseThinking = ""
        )
        assertEquals("gemini-4-neon-high", sameIdBody.getString("modelId"))
        assertFalse(sameIdBody.has("thinking"))
    }

    @Test
    fun antigravity_badgeReflectsSwitchedThinkingTierImmediately() {
        val xhigh = antigravitySettings(currentModelId = "gemini-4-neon-xhigh")
        assertEquals("Gemini 4 Neon · 极高", SessionCapabilities.formatModelSettingsBadge(xhigh))

        val medium = antigravitySettings(currentModelId = "gemini-4-neon-medium")
        assertEquals("Gemini 4 Neon · 中", SessionCapabilities.formatModelSettingsBadge(medium))

        val low = antigravitySettings(currentModelId = "gemini-4-neon-low")
        assertEquals("Gemini 4 Neon · 低", SessionCapabilities.formatModelSettingsBadge(low))
    }

    @Test
    fun codex_switchesThinkingOnly_modelOnly_andAutoResolvesUnsupportedThinking() {
        val ms = codexSettings(currentModelId = "gpt-6.2-sol", currentThinking = "high", revision = "rev-cx-1")

        // 1. Draft preserves both model and thinking for select-mode platforms.
        val (draftModel, draftThinking) = SessionCapabilities.resolveDraftModelSelection(ms)
        assertEquals("gpt-6.2-sol", draftModel)
        assertEquals("high", draftThinking)

        // 2. Thinking-only switch (high -> xhigh) omits redundant modelId and sends thinking="xhigh".
        val thinkingOnly = SessionCapabilities.buildModelSettingsPatchBody(
            ms = ms,
            modelId = "gpt-6.2-sol",
            thinking = "xhigh",
            baseRevision = "rev-cx-1",
            baseModelId = "gpt-6.2-sol",
            baseThinking = "high"
        )
        assertEquals("rev-cx-1", thinkingOnly.getString("revision"))
        assertFalse(thinkingOnly.has("modelId"))
        assertEquals("xhigh", thinkingOnly.getString("thinking"))

        // 3. Switching to a model that does not support "xhigh" resolves to that model's defaultThinking ("medium").
        val miniOpt = ms.options.first { it.id == "gpt-6.1-mini" }
        val resolvedThink = SessionCapabilities.resolveThinkingForModel(miniOpt, "xhigh")
        assertEquals("medium", resolvedThink)

        val modelAndThink = SessionCapabilities.buildModelSettingsPatchBody(
            ms = ms,
            modelId = "gpt-6.1-mini",
            thinking = resolvedThink,
            baseRevision = "rev-cx-1",
            baseModelId = "gpt-6.2-sol",
            baseThinking = "high"
        )
        assertEquals("gpt-6.1-mini", modelAndThink.getString("modelId"))
        assertEquals("medium", modelAndThink.getString("thinking"))
        assertTrue(modelAndThink.has("revision"))
    }
}
