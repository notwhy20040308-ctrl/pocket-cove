package com.lumi.agentpocket

import android.os.ParcelFileDescriptor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TelemetryCallRangeInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassSheetPagesWrapAndCallsHeaderScrolls() = checkSheetGestures(paper = false)

    @Test fun paperSheetPagesWrapAndCallsHeaderScrolls() = checkSheetGestures(paper = true)

    private fun checkSheetGestures(paper: Boolean) {
        val scenario = WorkbenchModels.FixtureScenario.DUAL_WINDOW
        val session = PocketModels.SessionItem().apply {
            id = "antigravity:telemetry-gestures"
            agent = "antigravity"
        }
        val telemetry = SessionTelemetryModels.fixtureTelemetry(scenario, session.id, session.agent)
        val steps = requireNotNull(telemetry.stepsPage)
        val records = List(30) { index ->
            steps.items.first().copy(stepId = "step-$index", stepIndex = index + 1)
        }
        val state = AgentPocketUiState(
            activeSession = session,
            sessionTelemetry = telemetry.copy(
                stepsPage = steps.copy(items = records, returnedCount = records.size, totalCount = records.size)
            )
        ).chatProjection()
        val dismissals = AtomicInteger()
        compose.setContent {
            CompositionLocalProvider(LocalPaperJournal provides paper) {
                UnifiedModelQuotaContextSheet(
                    state = state,
                    hasModelSettings = false,
                    night = false,
                    palette = "mint",
                    onFetchModelSettings = {},
                    onSaveModelSettings = { _, _, _ -> },
                    onRefreshStatus = {},
                    onSelectFixtureScenario = {},
                    onDismiss = { dismissals.incrementAndGet() }
                )
            }
        }

        val overview = compose.onNode(hasText("概览") and isSelectable())
        val context = compose.onNode(hasText("上下文") and isSelectable())
        val calls = compose.onNode(hasText("调用明细") and isSelectable())
        val pages = compose.onNodeWithTag("telemetry-tab-pages")
        val summary = compose.onNodeWithContentDescription("平均缓存命中", substring = true)
        overview.assertIsSelected()
        pages.performTouchInput { swipeRight(startX = width * 0.12f, endX = width * 0.88f) }
        calls.assertIsSelected()
        summary.assertIsDisplayed()
        compose.onNodeWithText("调用记录").assertIsDisplayed()
        pages.performTouchInput { swipeUp(startY = height * 0.15f, endY = 1f) }
        pages.performTouchInput { swipeUp(startY = height * 0.85f, endY = 1f) }
        summary.assertIsNotDisplayed()
        compose.onNodeWithText("调用记录").assertIsNotDisplayed()
        pages.performTouchInput { swipeLeft(startX = width * 0.88f, endX = width * 0.12f) }
        overview.assertIsSelected()
        context.performClick().assertIsSelected()
        compose.onNodeWithText("当前上下文窗口构成").assertIsDisplayed()
        calls.performClick().assertIsSelected()
        swipeFromRightScreenEdge()
        overview.assertIsSelected()
        compose.onNodeWithText("会话状态").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissals.get()) }
    }

    private fun swipeFromRightScreenEdge() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val display = instrumentation.targetContext.resources.displayMetrics
        val right = display.widthPixels - 2
        val end = display.widthPixels / 5
        val y = display.heightPixels - (120 * display.density).toInt()
        val output = instrumentation.uiAutomation.executeShellCommand("input swipe $right $y $end $y 300")
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    @Test fun changingRangeNeverRequestsPagesAndFooterRequestsExactlyOne() {
        val calls = AtomicInteger()
        val initial = SessionTelemetryModels.fixtureTelemetry(
            WorkbenchModels.FixtureScenario.DUAL_WINDOW, "codex:ui-test", "codex")
        val partial = initial.copy(stepsPage = initial.stepsPage!!.copy(hasMore = true, nextBeforeStep = "older"))
        compose.setContent {
            TelemetryStepsTabContent(partial, "all", false, false, null, false, "mint") {
                calls.incrementAndGet()
            }
        }
        for (label in listOf("本周", "全部", "今日", "本周", "全部")) {
            compose.onNode(hasText(label) and isSelectable()).performClick()
            compose.runOnIdle { assertEquals(0, calls.get()) }
        }
        compose.onNodeWithText("继续读取更早调用").performClick()
        compose.runOnIdle { assertEquals(1, calls.get()) }
    }
    @Test fun secondTapDuringExpansionClosesRowAndItCanOpenAgain() {
        val initial = SessionTelemetryModels.fixtureTelemetry(
            WorkbenchModels.FixtureScenario.DUAL_WINDOW, "codex:animation", "codex")
        compose.setContent {
            TelemetryStepsTabContent(initial, "all", false, false, null, false, "mint") {}
        }
        val row = compose.onNodeWithText("#12")
        val expandedRow = compose.onNode(hasText("#12") and hasText("输入总量"))
        compose.mainClock.autoAdvance = false
        row.performClick()
        compose.mainClock.advanceTimeBy(64)
        row.performClick()
        compose.mainClock.advanceTimeBy(320)
        expandedRow.assertDoesNotExist()
        row.performClick()
        compose.mainClock.advanceTimeBy(320)
        expandedRow.assertExists()
    }

}
