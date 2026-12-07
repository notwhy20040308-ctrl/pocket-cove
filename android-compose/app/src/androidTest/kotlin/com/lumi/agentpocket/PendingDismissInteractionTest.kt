package com.lumi.agentpocket

import android.graphics.Bitmap
import android.app.NotificationManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class PendingDismissInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassSkip() = exercise(false)
    @Test fun paperDelete() = exercise(true)

    @Test fun clearedSnapshotRetractsOnlyItsOwnSystemNotificationAfterRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(TaskNotifications.allowed(context))
        val manager = context.getSystemService(NotificationManager::class.java)
        val scope = java.util.UUID.randomUUID().toString()
        val first = PendingInteraction(1, "pi_first", 1, "codex:fixture", "codex", "question", "pending")
        val second = first.copy(interactionId = "pi_second")
        fun state(vararg cards: PendingInteraction) = PendingInteractionsState(scopeId = scope, ready = true,
            data = PendingProjection(cards = cards.associateBy { it.interactionId }))
        fun visible(id: String) = manager.activeNotifications.any { it.tag == "pending:$scope:$id" }
        PocketStore(context, scope).use { store ->
            store.put("task_notifications_enabled_at", "1")
            try {
                PendingNotifications(context, store).reconcile(state(first, second))
                compose.waitUntil(5000) { visible(first.interactionId) && visible(second.interactionId) }
                PendingNotifications(context, store).reconcile(state(second))
                compose.waitUntil(5000) { !visible(first.interactionId) && visible(second.interactionId) }
            } finally {
                PendingNotifications(context, store).reconcile(state())
            }
        }
        context.deleteDatabase(HostIndex.database(scope))
    }

    private fun exercise(paper: Boolean) {
        val device = InstrumentationRegistry.getInstrumentation()
        val context = device.targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val cache = object : PendingCache {
            override fun restore(scopeId: String) = PendingProjection()
            override fun store(scopeId: String, data: PendingProjection) = Unit
        }
        val controller = PendingInteractionsController(scope, cache, { error("Offline fixture") }, { "" }, {})
        val question = PendingQuestion("q", "请选择安装方式", "single", "alternative", sensitive = false,
            options = listOf(PendingOption("usb", "USB 安装"), PendingOption("apk", "下载安装包")))
        val card = PendingInteraction(1, "pi_fixture", 1, "codex:fixture", "codex", "question", "pending",
            question.prompt, "available", true, question = PendingQuestions(listOf(question)))
        val hits = mutableListOf<String>()
        fun capture(stage: String) {
            if (InstrumentationRegistry.getArguments().getString("captureViewport") != "true") return
            compose.waitForIdle()
            // Wait for the rendered window (including popup animation) to reach SurfaceFlinger.
            device.uiAutomation.waitForIdle(500, 5000)
            device.uiAutomation.takeScreenshot().recycle()
            android.os.SystemClock.sleep(300)
            val name = (if (paper) "paper" else "glass") + "-$stage.png"
            val screenshot = device.uiAutomation.takeScreenshot()
            File(context.cacheDir, name).outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
        }
        try {
            if (paper) GlassProbe.testTrace = GlassTrace { hits.add(it) }
            controller.enterOfflineDemo(listOf(card))
            compose.setContent {
                CompositionLocalProvider(LocalPendingInteractionsController provides controller, LocalPaperJournal provides paper) {
                    Box(Modifier.fillMaxSize().background(if (paper) Color(0xFFF6F1E5) else Color(0xFFE9F5ED)).navigationBarsPadding(),
                        contentAlignment = Alignment.BottomCenter) {
                        PendingInteractionChatDock(card.sessionId, false, "mint", paper)
                    }
                }
            }
            val collapse = context.getString(R.string.chat_pending_collapse_desc)
            compose.waitUntil(5000) { compose.onAllNodesWithContentDescription(collapse).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("USB 安装").assertIsDisplayed()
            capture("expanded")
            compose.onNodeWithContentDescription(collapse).performClick()
            compose.onNodeWithText("USB 安装").assertDoesNotExist()
            capture("collapsed")
            compose.onNodeWithContentDescription(context.getString(R.string.chat_pending_expand_desc)).performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.chat_topbar_more_actions)).performClick()
            val skip = compose.onNodeWithText(context.getString(R.string.chat_pending_skip_notice))
            val delete = compose.onNodeWithText(context.getString(R.string.common_delete))
            skip.assertIsDisplayed()
            delete.assertIsDisplayed()
            capture("menu")
            (if (paper) delete else skip).performClick()
            compose.waitUntil(5000) { controller.state.value.items().isEmpty() }
            compose.onNodeWithText("USB 安装").assertDoesNotExist()
            if (paper) assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = null
            controller.close()
            scope.cancel()
        }
    }
}
