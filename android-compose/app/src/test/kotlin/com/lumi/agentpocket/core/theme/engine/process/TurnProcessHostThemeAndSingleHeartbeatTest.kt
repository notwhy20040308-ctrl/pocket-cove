package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnProcessHostThemeAndSingleHeartbeatTest {
    @Test
    fun hostResolvedTurnProcessThemeSupportsAnyInjectedSkinWithoutRegistryBranching() {
        val customAccent = Color(0xFF4F46E5)
        val customUiProvider = object : UiSurfaceProvider by GlassUiSurfaceProvider {
            override val skinId: String = "custom_indigo_host"
            override val supportsLiveBackdrop: Boolean = true
            override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens {
                val base = GlassUiSurfaceProvider.resolveTokens(night = night, palette = palette)
                return base.copy(
                    skinId = "custom_indigo_host",
                    colors = base.colors.copy(accent = customAccent),
                )
            }
        }
        val hostTheme = resolveTurnProcessHostTheme(
            surfaceProvider = customUiProvider,
            night = true,
            palette = "mint",
        )
        assertEquals("custom_indigo_host", hostTheme.tokens.skinId)
        assertEquals("custom_indigo_host", hostTheme.uiTokens.skinId)
        assertSame(customUiProvider, hostTheme.uiSurfaceProvider)
        assertEquals(customAccent, hostTheme.uiTokens.colors.accent)
        assertFalse(hostTheme.isEditorialPaper)

        val paperTheme = resolveTurnProcessHostTheme(
            surfaceProvider = BuiltInSkinsBootstrap.resolveProvider("paper_journal"),
            night = false,
            palette = "mint",
        )
        assertEquals("paper_journal", paperTheme.tokens.skinId)
        assertSame(PaperUiSurfaceProvider, paperTheme.uiSurfaceProvider)
        assertTrue(paperTheme.isEditorialPaper)
    }

    @Test
    fun pagedLeadingMidTurnBurstFoldsIntoConcludingReplyAndEmitsSingleHeartbeat() {
        fun assistantMsg(id: String, phase: String, text: String) = JSONObject()
            .put("id", id)
            .put("role", "assistant")
            .put("status", "final")
            .put("text", text)
            .put("createdAt", "2026-12-05T14:50:00Z")
            .put("meta", JSONObject().put("phase", phase).put("hasToolActivity", true))
            .put("toolActivity", JSONArray().put(JSONObject().put("id", "t-$id").put("name", "read").put("state", "returned")))

        val turns = PocketModels.buildMapFromMessages(
            "antigravity:p2h0",
            listOf(
                assistantMsg("ag-6893", "final_answer", "W4 done"),
                assistantMsg("ag-6895", "commentary", "Wave 2 running"),
                assistantMsg("ag-6899", "final_answer", "check_structure passed"),
                assistantMsg("ag-6901", "commentary", "1237/1238 passed"),
                assistantMsg("ag-6938", "final_answer", "Final delivery"),
                JSONObject().put("id", "ag-6939").put("role", "user").put("status", "final").put("text", "Next question"),
                assistantMsg("ag-6940", "commentary", "Checking step 1"),
                assistantMsg("ag-6946", "commentary", "Checking step 2"),
            ),
        ).turns

        val collapsed = TurnStreamProjection(turns, tailActive = true)
        // Leading mid-turn burst folds cleanly under ag-6938 even though the opening user turn is on an older page.
        assertEquals(listOf("ag-6938", "ag-6939", "ag-6940", "ag-6946"), collapsed.visibleTurns.map { it.id })
        assertEquals(listOf("ag-6893", "ag-6895", "ag-6899", "ag-6901"), collapsed.processEntries("ag-6938").map { it.id })

        // Even when expanded AND while the trailing turn is still active (two commentary bubbles),
        // at most ONE heartbeat trigger is allowed per contiguous assistant burst!
        val expanded = TurnStreamProjection(turns, tailActive = true, expandedMainIds = setOf("ag-6938"))
        val triggers = resolveSingleProcessTriggerIds(expanded.visibleTurns.asReversed(), expanded)
        assertEquals(setOf("ag-6938", "ag-6946"), triggers)
    }
}
