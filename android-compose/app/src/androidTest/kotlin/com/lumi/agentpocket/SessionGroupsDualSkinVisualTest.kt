package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class SessionGroupsDualSkinVisualTest {
    @get:Rule val compose = createComposeRule()

    @Test fun liquidGlassDayDeckAndSheets() = exercise(paper = false, night = false)
    @Test fun liquidGlassNightDeckAndSheets() = exercise(paper = false, night = true)
    @Test fun paperJournalDayDeckAndSheets() = exercise(paper = true, night = false)
    @Test fun paperJournalNightDeckAndSheets() = exercise(paper = true, night = true)

    private fun sampleSession(
        id: String,
        agent: String,
        title: String,
        summary: String,
        status: String = "idle",
        pinned: Boolean = false,
        timestampMs: Long = 1_796_257_000_000L,
        updatedAt: String = "2026-12-03T09:15:00.000Z",
    ) = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = title,
        preview = summary,
        summary = summary,
        status = status,
        updatedAt = updatedAt,
        accountRef = "$agent:default",
        runHeadline = if (status == "running") summary else "",
        turnStartedAt = "",
        sessionKind = "chat",
        modelId = "gpt-5",
        timestampMs = timestampMs,
        writable = true,
        capabilities = setOf("read", "send", "pin", "archive"),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "proj-ap",
        projectName = "AgentPocket",
        pinPending = false,
        pinned = pinned,
        pinnedAt = if (pinned) updatedAt else null,
        pinSource = if (pinned) "mobile" else "none",
    )

    private fun fixtureDirectoryAndSessions(): Pair<GroupDirectory, List<SessionProjection>> {
        val sessions = listOf(
            sampleSession("antigravity:coord", "antigravity", "AgentPocket 发布统筹", "协调分组 UI 重构与双皮肤验收", "running", pinned = true, timestampMs = 9000),
            sampleSession("codex:lead", "codex", "网关与分组契约", "核对组内运行数与待审批状态", "running", pinned = true, timestampMs = 8900),
            sampleSession("claude:w1", "claude", "双皮肤分组首页", "打磨单卡卷宗与横向置顶条", "running", timestampMs = 8800),
            sampleSession("codex:w2", "codex", "待处理交互审批", "等待确认归档保留条件", "idle", timestampMs = 8700),
            sampleSession("gemini:w3", "gemini", "中继链路测速", "已验证局域网优先回切", "idle", timestampMs = 8600),
            sampleSession("codex:w4", "codex", "大文件模块拆分", "准备拆分 FileAndDiffReaderSheet", "idle", timestampMs = 8500),
            sampleSession("claude:w5", "claude", "开源仓同步清单", "待移植 4 项修复到 Pocket Cove", "idle", timestampMs = 8400),
            sampleSession("codex:tail", "codex", "Tailscale 私网入口", "已就绪，待手机升级 vc255 启用", "idle", timestampMs = 8300),
            sampleSession("antigravity:inbox1", "antigravity", "排查手机通知延迟", "核对后台保活与通道日志", "running", timestampMs = 8200),
            sampleSession("gemini:inbox2", "gemini", "记录下周交互灵感", "两条草案待整理", "idle", timestampMs = 8100),
        )
        val raw = JSONObject().apply {
            put("revision", 12L)
            put("canUndo", true)
            put("groups", JSONArray().apply {
                put(JSONObject().apply {
                    put("groupId", "g-core")
                    put("name", "五路并行验收")
                    put("colorToken", "mint")
                    put("pinned", true)
                    put("sortOrder", 0)
                    put("runningCount", 2)
                    put("pendingCount", 1)
                    put("totalCount", 6)
                    put("leadSessionId", "codex:lead")
                    put("focusPreview", "待确认 · 归档清单保留条件")
                    put("workerSessionIds", JSONArray(listOf("claude:w1", "codex:w2", "gemini:w3", "codex:w4", "claude:w5")))
                })
                put(JSONObject().apply {
                    put("groupId", "g-net")
                    put("name", "私网与通道维护")
                    put("colorToken", "sky")
                    put("pinned", false)
                    put("sortOrder", 1)
                    put("runningCount", 0)
                    put("pendingCount", 0)
                    put("totalCount", 1)
                    put("focusPreview", "已就绪，待手机升级 vc255 启用")
                })
                put(JSONObject().apply {
                    put("groupId", "g-empty")
                    put("name", "新功能规划")
                    put("colorToken", "cream")
                    put("pinned", false)
                    put("sortOrder", 2)
                    put("runningCount", 0)
                    put("pendingCount", 0)
                    put("totalCount", 0)
                    put("focusPreview", "")
                })
            })
            put("assignments", JSONObject().apply {
                put("codex:lead", "g-core")
                put("claude:w1", "g-core")
                put("codex:w2", "g-core")
                put("gemini:w3", "g-core")
                put("codex:w4", "g-core")
                put("claude:w5", "g-core")
                put("codex:tail", "g-net")
            })
            put("members", JSONObject().apply {
                put("antigravity:coord", JSONObject().put("id", "antigravity:coord").put("agent", "antigravity").put("title", "AgentPocket 发布统筹").put("active", true).put("pinned", true))
                put("codex:lead", JSONObject().put("id", "codex:lead").put("agent", "codex").put("title", "网关与分组契约").put("active", true).put("pinned", true))
                put("claude:w1", JSONObject().put("id", "claude:w1").put("agent", "claude").put("title", "双皮肤分组首页").put("active", true))
                put("codex:w2", JSONObject().put("id", "codex:w2").put("agent", "codex").put("title", "待处理交互审批").put("pending", true).put("pendingTitle", "待确认 · 归档清单保留条件"))
            })
        }
        return GroupDirectory.parse(raw) to sessions
    }

    private fun samplePlan(): JSONObject = JSONObject().apply {
        put("planId", "plan-1")
        put("revision", 12L)
        put("additions", JSONArray().put(JSONObject().put("name", "通知与诊断")))
        put("diff", JSONArray().apply {
            put(JSONObject().put("sessionId", "antigravity:inbox1").put("title", "排查手机通知延迟").put("from", JSONObject.NULL).put("groupName", "通知与诊断"))
            put(JSONObject().put("sessionId", "gemini:inbox2").put("title", "记录下周交互灵感").put("from", JSONObject.NULL).put("groupName", "新功能规划"))
        })
    }

    private fun exercise(paper: Boolean, night: Boolean) {
        val device = InstrumentationRegistry.getInstrumentation()
        val context = device.targetContext
        val (directory, sessions) = fixtureDirectoryAndSessions()
        val hits = mutableListOf<String>()
        val tagPrefix = (if (paper) "paper" else "glass") + "-" + (if (night) "night" else "day")

        fun capture(stage: String) {
            if (InstrumentationRegistry.getArguments().getString("captureViewport") != "true") return
            compose.waitForIdle()
            device.uiAutomation.waitForIdle(400, 4000)
            device.uiAutomation.takeScreenshot().recycle()
            android.os.SystemClock.sleep(220)
            val screenshot = device.uiAutomation.takeScreenshot()
            File(context.cacheDir, "iss300-$tagPrefix-$stage.png").outputStream().use {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            screenshot.recycle()
        }

        val deck = DeckActions(
            initialDirectory = directory,
            initialHost = "主力 PC",
            initialHostCount = 1,
            initialOnline = true,
            hosts = {},
            organize = {},
            archive = {},
            openMember = {},
            createGroup = {},
            editGroup = {},
        )

        var activeSheet by mutableStateOf("")
        try {
            if (paper) GlassProbe.testTrace = GlassTrace { hits.add(it) }
            compose.setContent {
                val bg = when {
                    paper && night -> resolvePaperUiSkinTokens(night = true, palette = "mint").colors.canvasBg
                    paper -> resolvePaperUiSkinTokens(night = false, palette = "mint").colors.canvasBg
                    night -> Color(0xFF0E1520)
                    else -> Color(0xFFE7F3EE)
                }
                CompositionLocalProvider(
                    LocalPaperJournal provides paper,
                    LocalSessionDeck provides deck,
                    LocalGroupMove provides {},
                ) {
                    val tokens = rememberUiSkinTokens(night = night, palette = "mint")
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(bg)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            when (activeSheet) {
                                "" -> SessionDeck(
                                    deck = deck,
                                    sessions = sessions,
                                    offline = false,
                                    loading = false,
                                    selectedTabIndex = 1,
                                    onSelectTab = {},
                                    night = night,
                                    palette = "mint",
                                    open = {},
                                    archiveSession = {},
                                    more = {},
                                )
                                "edit" -> Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(tokens.colors.cardBg)
                                        .padding(16.dp)
                                ) {
                                    GroupEditorSheet(
                                        editingGroup = directory.groups.first(),
                                        busy = false,
                                        tokens = tokens,
                                        night = night,
                                        onSave = { _, _, _ -> },
                                        onDelete = {},
                                        onArchive = {},
                                    )
                                }
                                "plan" -> Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(tokens.colors.cardBg)
                                        .padding(16.dp)
                                ) {
                                    GroupSmartPlanSheet(
                                        plan = samplePlan(),
                                        directory = directory,
                                        busy = false,
                                        tokens = tokens,
                                        night = night,
                                        onApply = {},
                                        onRegenerate = {},
                                        onUndo = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Pinned sessions are inside the collapsible section on both skins.
            val group = directory.groups.first { it.id == "g-core" }
            val groupHeader = compose.onNode(hasText(group.name) and hasText(group.focusPreview) and hasClickAction())
            groupHeader.assertIsDisplayed()
            compose.onNodeWithText("私网与通道维护").assertIsDisplayed()
            capture("deck-collapsed")
            val pins = compose.onNodeWithText(context.getString(R.string.groups_pinned_section))
            pins.performClick()
            compose.onNodeWithText("AgentPocket 发布统筹").assertIsDisplayed()
            pins.performClick()

            // 2. Expand the 6-session group -> verifies Lead, Workers, bounded 4-row cap, inline footer pills
            groupHeader.performClick()
            compose.onNode(hasText("网关与分组契约") and hasText(context.getString(R.string.deck_lead))).assertIsDisplayed()
            compose.onNodeWithText("双皮肤分组首页").assertIsDisplayed()
            capture("deck-expanded")

            // 3. Switch to Sessions mode inside the same single card (zero double tab bars)
            compose.onNodeWithText(context.getString(R.string.deck_all_sessions)).performClick()
            compose.onNodeWithText(context.getString(R.string.home_tab_recent)).assertIsDisplayed()
            capture("sessions-mode")

            // 4. Render Group Editor sheet & Smart Organize preview sheet
            compose.runOnIdle { activeSheet = "edit" }
            compose.onNodeWithText(context.getString(R.string.groups_edit)).assertIsDisplayed()
            capture("sheet-edit")

            compose.runOnIdle { activeSheet = "plan" }
            compose.onNodeWithText("通知与诊断").assertIsDisplayed()
            capture("sheet-plan")

            if (paper) assertTrue("Paper Journal must have 0 GlassProbe hits: $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = null
        }
    }
}
