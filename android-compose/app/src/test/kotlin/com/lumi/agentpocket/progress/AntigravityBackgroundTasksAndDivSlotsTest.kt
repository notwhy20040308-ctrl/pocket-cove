package com.lumi.agentpocket

import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityBackgroundTasksAndDivSlotsTest {

    @Test
    fun backgroundTaskCountParsesIntoSessionItemAndDisplayStatus() {
        val raw = JSONObject()
            .put("id", "antigravity:conv-1")
            .put("agent", "antigravity")
            .put("status", "idle")
            .put("writable", true)
            .put(
                "extensions",
                JSONObject()
                    .put("backgroundActive", true)
                    .put("backgroundTaskCount", 6)
            )

        val item = PocketModels.SessionItem().apply {
            id = raw.optString("id")
            agent = raw.optString("agent")
            status = raw.optString("status")
            writable = raw.optBoolean("writable")
            this.raw = raw
            PocketModels.parseSessionExtensions(raw, this)
        }
        assertTrue(item.backgroundActive)
        assertEquals(6, item.backgroundTaskCount)
        assertEquals(6, item.forTheme().backgroundTaskCount)

        val display = SessionDisplayStatusResolver.resolve(
            status = item.status,
            activeSubagentCount = 0,
            backgroundActive = item.backgroundActive,
            backgroundTaskCount = item.backgroundTaskCount,
        )
        assertEquals(SessionDisplayKind.BACKGROUND_ACTIVE, display.kind)
        assertEquals(6, display.backgroundTaskCount)
        assertEquals("后台 6 个任务", display.directoryLabel)

        val cleared = item.withStatusUpdate("idle", null, false, null, null, 0)
        assertFalse(cleared.backgroundActive)
        assertEquals(0, cleared.backgroundTaskCount)
    }

    @Test
    fun idleBackgroundProgressRetainsActivitiesWithoutBlockingForegroundSendControls() {
        val bgPayload = JSONObject()
            .put("schemaVersion", 2)
            .put("sessionId", "antigravity:conv-1")
            .put("platform", "antigravity")
            .put("status", "idle")
            .put("headline", "后台 2 个任务进行中")
            .put("backgroundTaskCount", 2)
            .put(
                "activities",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "ag-bg:task-101")
                            .put("title", "Run gateway suite")
                            .put("toolKind", "background")
                            .put("state", "running")
                            .put("summary", "后台挂起 · task-101")
                    )
                    .put(
                        JSONObject()
                            .put("id", "ag-bg:task-102")
                            .put("title", "Run android check")
                            .put("toolKind", "background")
                            .put("state", "running")
                            .put("summary", "后台挂起 · task-102")
                    )
            )

        val parsed = RunProgressModels.parseProgressJson(bgPayload, "antigravity")
        assertEquals(2, parsed.backgroundTaskCount)
        assertTrue(RunProgressModels.hasActiveBackgroundTasks(parsed))
        assertEquals("后台 2 个任务进行中", RunProgressModels.resolveCompactHeadline(parsed, "idle"))

        // Background tasks must NEVER trick foreground send controls into thinking foreground is busy.
        assertFalse(hasActiveLiveRunProgress(parsed, parsed.activities, emptyList()))

        val rawSession = JSONObject()
            .put("id", "antigravity:conv-1")
            .put("agent", "antigravity")
            .put("status", "idle")
            .put("writable", true)
            .put("extensions", JSONObject().put("backgroundActive", true).put("backgroundTaskCount", 2))
        val session = PocketModels.SessionItem().apply {
            id = rawSession.optString("id")
            agent = rawSession.optString("agent")
            status = rawSession.optString("status")
            writable = rawSession.optBoolean("writable")
            raw = rawSession
            PocketModels.parseSessionExtensions(rawSession, this)
        }
        val initial = AgentPocketUiState(
            activeSession = session,
            sessions = listOf(session),
            chatStatus = "idle",
        )

        val progressOutcome = SessionStreamEventProcessor.applyProgressEventState(
            current = initial,
            sid = session.id,
            payload = bgPayload,
        )
        assertNotNull(progressOutcome.state.runProgress)
        assertEquals(2, progressOutcome.state.liveTools.size)

        // Status event while backgroundActive stays true keeps progress intact.
        val stillActiveOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = progressOutcome.state,
            sid = session.id,
            payload = JSONObject()
                .put("status", "idle")
                .put("extensions", JSONObject().put("backgroundActive", true).put("backgroundTaskCount", 2)),
            incomingBackgroundActive = true,
            incomingBackgroundTaskCount = 2,
        )
        assertNotNull(stillActiveOutcome.state.runProgress)
        assertEquals(2, stillActiveOutcome.state.liveTools.size)

        // Authoritative idle snapshot shrinking 2 -> 1 drops finished task immediately.
        val shrunkPayload = JSONObject(bgPayload.toString())
            .put("headline", "后台 1 个任务进行中")
            .put("backgroundTaskCount", 1)
            .put("activities", JSONArray().put(bgPayload.getJSONArray("activities").getJSONObject(0)))
        val shrunk = RunProgressModels.parseProgressJson(shrunkPayload, "antigravity", parsed)
        assertEquals(1, shrunk.backgroundTaskCount)
        assertEquals(1, shrunk.activities.size)

        // Status event clearing backgroundActive clears progress & tools cleanly.
        val clearedOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = stillActiveOutcome.state,
            sid = session.id,
            payload = JSONObject()
                .put("status", "idle")
                .put("extensions", JSONObject().put("backgroundActive", false).put("backgroundTaskCount", 0)),
            incomingBackgroundActive = false,
            incomingBackgroundTaskCount = 0,
        )
        assertNull(clearedOutcome.state.runProgress)
        assertTrue(clearedOutcome.state.liveTools.isEmpty())
        assertFalse(clearedOutcome.state.activeSession!!.backgroundActive)
        assertEquals(0, clearedOutcome.state.activeSession.backgroundTaskCount)
    }

    @Test
    fun glassLiveThemeParserParsesModalOverridesAndClampsBounds() {
        val card = JSONObject().put(
            "revision",
            "modal-r1",
        ).put(
            "palettes",
            JSONObject().put(
                "mint",
                JSONObject().put(
                    "day",
                    JSONObject()
                        .put("sheetTop", "#E8F6F2")
                        .put("sheetMid", "#DDF2EC")
                        .put("sheetBottom", "#D2ECE4")
                        .put("modalAlphaTop", 0.66)
                        .put("modalAlphaMid", 0.58)
                        .put("modalAlphaBot", 0.62)
                        .put("modalBlurDp", 22.5)
                        .put("sheetTopSheenAlpha", 0.31)
                        .put("sheetRimHighlightAlpha", 0.85),
                ),
            ),
        )
        val bundle = GlassLiveThemeParser.parseBundle(card)
        val day = bundle.palettes["mint"]?.day
        assertNotNull(day)
        assertNotNull(day!!.sheetTop)
        assertNotNull(day.sheetMid)
        assertNotNull(day.sheetBottom)
        assertEquals(0.66f, day.modalAlphaTop!!, 0.001f)
        assertEquals(0.58f, day.modalAlphaMid!!, 0.001f)
        assertEquals(0.62f, day.modalAlphaBot!!, 0.001f)
        assertEquals(22.5f, day.modalBlurDp!!, 0.01f)
        assertEquals(0.31f, day.sheetTopSheenAlpha!!, 0.001f)
        assertEquals(0.85f, day.sheetRimHighlightAlpha!!, 0.001f)
    }

    @Test
    fun chatDivSlotVariablesAndActionAllowlistWorkAcrossSkins() {
        val glassTokens = resolveGlassUiSkinTokens(night = false, palette = "mint")
        val v3Tokens = glassTokens.toDesignTokensV3()
        assertEquals(glassTokens.colors.accent, v3Tokens.accent)
        assertEquals(glassTokens.colors.inkPrimary, v3Tokens.inkPrimary)

        val vars = buildChatDivVariables(
            sessionId = "antigravity:abc",
            platform = "antigravity",
            chatStatus = "idle",
            sessionWritable = true,
            backgroundActive = true,
            backgroundTaskCount = 6,
            backgroundHeadline = "后台 6 个任务进行中",
            subagentActive = 1,
            subagentTotal = 4,
            tokens = glassTokens,
        )
        assertEquals("antigravity", vars["session_platform"])
        assertEquals(6L, vars["background_task_count"])
        assertEquals(true, vars["background_active"])
        assertEquals("mint", vars["palette"])

        var progressOpened = false
        var subagentsOpened = false
        var toastMsg = ""
        assertTrue(dispatchPocketDivAction("pocket://action/open-progress", onOpenProgress = { progressOpened = true }))
        assertTrue(progressOpened)
        assertTrue(dispatchPocketDivAction("pocket://action/open-subagents", onOpenSubagents = { subagentsOpened = true }))
        assertTrue(subagentsOpened)
        assertTrue(dispatchPocketDivAction("pocket://action/toast?msg=%E5%B7%B2%E5%88%B7%E6%96%B0", onToast = { toastMsg = it }))
        assertEquals("已刷新", toastMsg)
        // Unsafe or unknown actions MUST be rejected cleanly.
        assertFalse(dispatchPocketDivAction("https://evil.example/run", onOpenProgress = { progressOpened = false }))
        assertFalse(dispatchPocketDivAction("pocket://action/exec-shell", onToast = { toastMsg = "bad" }))
    }
}
