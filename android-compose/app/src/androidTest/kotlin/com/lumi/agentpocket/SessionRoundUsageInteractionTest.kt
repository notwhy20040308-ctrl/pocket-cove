package com.lumi.agentpocket

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class SessionRoundUsageInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun glassContextSwitchPagerAndReopen() = checkContext(paper = false)
    @Test fun paperContextSwitchPagerAndReopenWithoutGlassProbe() = checkContext(paper = true)

    @OptIn(ExperimentalTestApi::class)
    private fun checkContext(paper: Boolean) {
        val sid = "codex:usage-check-" + UUID.randomUUID()
        val store = SessionRoundUsageStore(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val building = AtomicBoolean(false)
        val remote: (RoundPageKey, String?, String?) -> RoundUsageResponse? = { key, before, etag ->
            if (building.get()) RoundUsageResponse(RoundPageStatus.Building)
            else when (key.part) {
                RoundUsagePart.Rounds -> {
                    if (etag == "round-etag") null
                    else RoundUsageResponse(RoundPageStatus.Ready, roundPage(key.agent, before), "round-etag")
                }
                RoundUsagePart.Agents -> if (etag == "agents-etag") null else RoundUsageResponse(
                    RoundPageStatus.Ready, agentPage(before), "agents-etag"
                )
            }
        }
        fun controller() = SessionRoundUsageQueries(store, scope, { "iss258" }, remote)
        val activeController = mutableStateOf(controller())
        val shown = mutableStateOf(true)
        val scenario = WorkbenchModels.FixtureScenario.DUAL_WINDOW
        val session = PocketModels.SessionItem().apply { id = sid; agent = "codex" }
        val state = AgentPocketUiState(
            activeSession = session,
            sessionTelemetry = SessionTelemetryModels.fixtureTelemetry(scenario, sid, "codex")
        ).chatProjection()
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        val contextTab = context.getString(R.string.chat_telemetry_tab_context)
        val window = context.getString(R.string.chat_round_window)
        val rounds = context.getString(R.string.chat_round_by_round)
        val all = context.getString(R.string.chat_round_all_agents)
        val agentsRail = context.getString(R.string.chat_round_scroll_agents)
        val chars = context.getString(R.string.chat_round_chars)
        val skin = if (paper) "paper" else "glass"
        try {
            compose.setContent {
                CompositionLocalProvider(LocalPaperJournal provides paper, LocalSessionRoundUsage provides activeController.value) {
                    if (shown.value) UnifiedModelQuotaContextSheet(
                        state = state, hasModelSettings = false, night = false, palette = "mint",
                        onFetchModelSettings = {}, onSaveModelSettings = { _, _, _ -> }, onRefreshStatus = {},
                        onSelectFixtureScenario = {}, onDismiss = { shown.value = false }
                    )
                }
            }

            fun openContext() = compose.onNode(hasText(contextTab) and isSelectable()).performClick().assertIsSelected()
            openContext()
            compose.onNode(hasText(window) and isSelectable()).assertIsSelected()
            screenshot("$skin-window")
            compose.onNode(hasText(rounds) and isSelectable()).performClick()
            compose.waitUntilAtLeastOneExists(hasText("核对出库记录并生成差异表", substring = true))
            val latest = compose.onNodeWithText("核对出库记录并生成差异表", substring = true)
            // Reverse an expansion before the transition settles.
            compose.mainClock.autoAdvance = false
            latest.performClick()
            compose.mainClock.advanceTimeBy(64)
            latest.performClick()
            compose.mainClock.advanceTimeBy(340)
            compose.onNodeWithText(chars, substring = true).assertDoesNotExist()
            latest.performClick()
            compose.mainClock.advanceTimeBy(340)
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText(chars, substring = true).assertIsDisplayed()
            screenshot("$skin-expanded")

            compose.onNodeWithText(all).performClick()
            compose.onNodeWithTag("round-agents-list").assertIsDisplayed()
            val rail = compose.onNodeWithContentDescription(agentsRail)
            rail.performTouchInput {
                down(Offset(centerX, height * 0.18f))
                moveTo(Offset(centerX, height * 0.9f))
                moveTo(Offset(centerX, height * 0.48f))
                up()
            }
            screenshot("$skin-agent-list")
            val back = instrumentation.uiAutomation.executeShellCommand("input keyevent 4")
            ParcelFileDescriptor.AutoCloseInputStream(back).use { it.readBytes() }
            compose.onNodeWithTag("round-usage-list").assertIsDisplayed()
            compose.onNodeWithText(all).performClick()
            val list = compose.onNodeWithTag("round-agents-list")
            list.performScrollToNode(hasText(context.getString(R.string.chat_round_more_agents)))
            compose.onNodeWithText(context.getString(R.string.chat_round_more_agents)).performClick()
            compose.waitUntil(8_000) {
                activeController.value.reading.value?.agents?.content?.agents?.any { it.agentId == "package-check" } == true
            }
            list.performScrollToNode(hasText("包装校验助手", substring = true))
            compose.onNodeWithText("包装校验助手", substring = true).performClick()
            compose.waitUntilAtLeastOneExists(hasText("包装封签核对", substring = true))
            val roll = compose.onNodeWithTag("round-usage-list")
            roll.performTouchInput { swipeUp(startY = height * 0.86f, endY = height * 0.25f, durationMillis = 500) }
            val sessionKey = RoundSessionKey("iss258", sid)
            val pageKey = RoundPageKey(sessionKey, RoundUsagePart.Rounds, "package-check")
            compose.waitUntil { store.position(pageKey).index > 0 }
            val position = store.position(pageKey)
            screenshot("$skin-agent-rounds")

            compose.runOnIdle { shown.value = false }
            compose.waitForIdle()
            building.set(true)
            compose.runOnIdle { activeController.value = controller(); shown.value = true }
            openContext()
            compose.onNode(hasText(rounds) and isSelectable()).assertIsSelected()
            compose.waitUntil(8_000) {
                activeController.value.reading.value?.rounds?.status == RoundPageStatus.Building
            }
            compose.onNodeWithTag("round-usage-list").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals("package-check", activeController.value.reading.value?.agent?.agentId)
                assertEquals(position.rowKey, store.position(pageKey).rowKey)
                assertEquals(position.offset, store.position(pageKey).offset)
                if (paper) assertTrue("Paper used GlassProbe: $hits", hits.isEmpty())
            }
            screenshot("$skin-reopened")
        } finally {
            compose.mainClock.autoAdvance = true
            GlassProbe.testTrace = previous
            scope.cancel()
            store.removeSession(RoundSessionKey("iss258", sid))
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val file = File(context.filesDir, "$name.png")
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun roundPage(agent: String, before: String?): RoundUsagePage {
        val metrics = mapOf(
            "userTokens" to RoundMetric(61, "measured"),
            "intermediateTokens" to RoundMetric(2057, "partial"),
            "outputTokens" to RoundMetric(218, "estimated"),
            "toolTokens" to RoundMetric(1981, "measured"),
            "agentReportTokens" to RoundMetric(76, "estimated"),
            "otherInputTokens" to RoundMetric(null, "unknown"),
            "finalTokens" to RoundMetric(182, "estimated"),
            "processTokens" to RoundMetric(null, "unknown"),
            "finalChars" to RoundMetric(217, "measured")
        )
        val previews = listOf("复核退回包裹的标签", "检查签收单的日期与批号", "汇总售后回访结果", "比对两次库位调整")
        val rounds = List(if (before == null) 20 else 8) { index ->
            val ordinal = if (before == null) 28 - index else 8 - index
            val title = when {
                index == 0 && before == null && agent == MAIN_ROUND_AGENT -> "核对出库记录并生成差异表"
                index == 0 && before == null -> "包装封签核对"
                else -> previews[index % previews.size] + " · ${1000 + ordinal}"
            }
            UsageRound("epoch-a", "turn-$ordinal", ordinal, title = title,
                status = if (ordinal == 27) "interrupted" else "completed", metrics = metrics)
        }
        return RoundUsagePage("round-revision", if (before == null) "round-old" else null, rounds = rounds)
    }

    private fun agentPage(before: String?): RoundUsagePage {
        val agents = if (before == null) listOf(mainRoundAgent) + List(22) { index ->
            val label = listOf("库存盘点", "出库记录", "回放流程", "托运标签", "售后回访")[index % 5]
            RoundAgent("agent-$index", "subagent", "$label · ${index + 1}", "2026-12-01T12:00:${(59 - index)}Z")
        } else listOf(RoundAgent("package-check", "subagent", "包装校验助手", "2026-12-01T11:59:00Z"))
        return RoundUsagePage("agents-revision", if (before == null) "agents-old" else null, agents = agents)
    }
}
