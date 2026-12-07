package com.lumi.agentpocket

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class TurnActionInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperMenuAndConfirmation() = confirm(paper = true)
    @Test fun glassMenuAndConfirmation() = confirm(paper = false)

    @OptIn(ExperimentalTestApi::class)
    private fun confirm(paper: Boolean) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val refreshSignal = TurnActionRefreshSignal(false, "last", 0, 0L)
        val requests = CopyOnWriteArrayList<JSONObject>()
        val client = TurnActionClient { method, _, body ->
            if (method == "GET") JSONObject("""{"expectedTurnId":"last","turnActions":{
                "rollbackTurn":{"supported":true,"available":true},
                "resetSession":{"supported":true,"available":false,"reason":"Fixture cannot restore session settings"}}}""")
            else JSONObject().also {
                val posted = requireNotNull(body)
                requests.add(posted)
                it.put("operationId", posted.getString("operationId")).put("rolledBack", true)
            }
        }
        val trace = CopyOnWriteArrayList<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { trace.add(it) }
        try {
            compose.setContent {
                var menu by remember { mutableStateOf(true) }
                CompositionLocalProvider(LocalPaperJournal provides paper) {
                    ProvideTurnActions("fixture:actions", client, false, "mint", refreshSignal, finished = {}) {
                        TextButton({ menu = true }) { Text("•••") }
                        AdaptiveDropdownMenu(menu, { menu = false }, false) {
                            TurnActionItems("fixture:actions", null, paper = paper, refreshKey = refreshSignal) { menu = false }
                        }
                    }
                }
            }
            val rollback = ctx.getString(R.string.turn_rollback)
            fun select() {
                compose.waitUntilAtLeastOneExists(hasText(rollback))
                compose.onNodeWithText(ctx.getString(R.string.turn_reset)).assertIsNotEnabled()
                compose.onNodeWithText("Fixture cannot restore session settings", substring = true).assertIsDisplayed()
                compose.onNodeWithText(rollback).performClick()
                compose.onNodeWithText(ctx.getString(R.string.turn_confirm_rollback)).assertIsDisplayed()
            }
            select()
            compose.waitForIdle()
            val skin = if (paper) "paper" else "glass"
            val screenshot = compose.onNode(isDialog(), useUnmergedTree = true).captureToImage().asAndroidBitmap()
            try {
                ctx.openFileOutput("turn-confirm-$skin.png", 0).use { output ->
                    check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
                }
            } finally { screenshot.recycle() }
            compose.onNodeWithText(ctx.getString(android.R.string.cancel), ignoreCase = true).performClick()
            assertTrue(requests.isEmpty())
            compose.onNodeWithText("•••").performClick()
            select()
            compose.onNodeWithText(ctx.getString(android.R.string.ok), ignoreCase = true).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { requests.size == 1 }
            assertEquals("last", requests.single().getString("expectedTurnId"))
            assertEquals("rollbackTurn", requests.single().getString("action"))
            if (paper) assertTrue(trace.toString(), trace.isEmpty()) else assertTrue(trace.isNotEmpty())
        } finally { GlassProbe.testTrace = previous }
    }

    @Test fun paperNativeReplyUsesTurnOnly() = verifyNativeDetail(paper = true, multiple = false)
    @Test fun glassNativeReplyUsesTurnOnly() = verifyNativeDetail(paper = false, multiple = false)
    @Test fun paperNativeReplyChoosesSameTurnInput() = verifyNativeDetail(paper = true, multiple = true)
    @Test fun glassNativeReplyChoosesSameTurnInput() = verifyNativeDetail(paper = false, multiple = true)

    @OptIn(ExperimentalTestApi::class)
    private fun verifyNativeDetail(paper: Boolean, multiple: Boolean) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val platform = if (multiple) "codex" else "antigravity"
        val sessionId = "$platform:s99"
        val turnId = if (multiple) "native-99/step" else "ag-30"
        val inputId = if (multiple) "input-b" else "ag-30"
        val rootPath = "/api/agents/sessions/$platform%3As99/turn-actions"
        val turnQuery = if (multiple) "$rootPath?turnId=native-99%2Fstep" else "$rootPath?turnId=ag-30"
        val pairQuery = "$turnQuery&messageId=$inputId"
        val actionReads = CopyOnWriteArrayList<String>()
        val historyReads = CopyOnWriteArrayList<String>()
        val posts = CopyOnWriteArrayList<JSONObject>()
        val confirmationFinished = CopyOnWriteArrayList<JSONObject>()
        val runningFlag = java.util.concurrent.atomic.AtomicBoolean(!multiple)
        val client = TurnActionClient { method, path, body ->
            when {
                method == "GET" && path == "/api/health?readonly=1" ->
                    JSONObject("""{"app":"agent-pocket-gateway","version":"0.1.0-coordination.176"}""")
                method == "GET" && path.contains("/messages") -> {
                    historyReads += path
                    error("Turn actions must use their own selection endpoint")
                }
                method == "GET" -> {
                    actionReads += path
                    when {
                        path == turnQuery && multiple -> JSONObject("""{"expectedTurnId":"guard-for-head",
                            "selection":{"status":"ambiguous","candidates":[
                            {"turnId":"$turnId","messageId":"input-a"},{"turnId":"$turnId","messageId":"input-b"}]},
                            "turnActions":{"rollbackTurn":{"supported":true,"available":false}}}""")
                        path == pairQuery && multiple || path == turnQuery && !multiple -> {
                            val available = !runningFlag.get()
                            JSONObject("""{"expectedTurnId":"guard-for-head","turnActions":{
                                "rollbackTurn":{"supported":true,"available":$available,"mode":"native"}},
                                "input":{"messageId":"$inputId","text":"Second steer"},
                                "rollbackPreview":{"fileChanges":[{"path":"native.txt","action":"modify"}]}}""").also {
                                if (!available) it.getJSONObject("turnActions").getJSONObject("rollbackTurn")
                                    .put("reason", "Waiting for the running turn")
                            }
                        }
                        else -> error("Unexpected selector: $path")
                    }
                }
                method == "POST" -> {
                    assertEquals(rootPath, path)
                    val sent = requireNotNull(body)
                    posts += sent
                    JSONObject().put("operationId", sent.getString("operationId")).put("rolledBack", true)
                }
                else -> error("Unexpected method: $method")
            }
        }
        val rows = listOf(
            JSONObject("""{"id":"unlisted","role":"user","turnId":"$turnId","status":"final","text":"Unlisted user"}"""),
            JSONObject("""{"id":"$inputId","role":"user","turnId":"$turnId","status":"final","text":"Second steer"}"""),
            JSONObject("""{"id":"reply","role":"assistant","turnId":"$turnId","status":"final","text":"Native assistant result","meta":{"phase":"final_answer"}}"""),
            JSONObject("""{"id":"system-reply","role":"assistant","status":"final","text":"System continuation","meta":{"phase":"final_answer"}}""")
        )
        val live = mutableStateOf(AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = sessionId
                agent = platform
                status = "idle"
                writable = true
                capabilities.add("turnActions")
            },
            chatStatus = if (multiple) "idle" else "running",
            connMeta = PocketModels.ConnectionMeta().apply { online = true },
            hasOlderMessages = true,
            mapData = PocketModels.buildMapFromMessages(sessionId, rows)
        ))
        val continuity = ChatContinuity()
        fun signal(state: AgentPocketUiState) = state.chatProjection().let {
            it.turnActionRefreshSignal(requireNotNull(it.activeSession))
        }
        val trace = CopyOnWriteArrayList<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { trace.add(it) }
        try {
            compose.setContent {
                val state = live.value.chatProjection()
                CompositionLocalProvider(
                    LocalPaperJournal provides paper,
                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                    LocalReduceMotion provides true
                ) {
                    AgentPocketTheme(false) {
                        ProvideTurnActions(sessionId, client, false, "mint", signal(live.value),
                            readCurrentRefresh = { signal(live.value) }, finished = { confirmationFinished += it }) {
                            NativeChatScreen(state, resources, continuity, { true }, paper)
                        }
                    }
                }
            }
            fun openDetails(text: String) {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
                compose.onNodeWithText(text, useUnmergedTree = true).performTouchInput { click() }
            }
            fun dismissDetails() = compose.runOnIdle { continuity.turnInspectorSelection.value = null }
            fun button(id: Int) = compose.onNodeWithText(ctx.getString(id))
            val rollback = hasText(ctx.getString(R.string.turn_rollback)) and hasClickAction() and isEnabled()

            openDetails("System continuation")
            button(R.string.turn_actions_target_missing_turn_id).assertIsDisplayed()
            assertTrue(actionReads.isEmpty())
            dismissDetails()

            if (multiple) {
                openDetails("Unlisted user")
                compose.waitUntilAtLeastOneExists(hasText(ctx.getString(R.string.turn_actions_target_not_found)))
                assertEquals(listOf(turnQuery), actionReads.toList())
                assertTrue(posts.isEmpty())
                dismissDetails()
            }

            openDetails("Native assistant result")
            if (multiple) {
                val candidate = hasText("Second steer") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
                compose.waitUntilAtLeastOneExists(candidate)
                assertEquals(listOf(turnQuery, turnQuery), actionReads.toList())
                compose.onNode(rollback).assertDoesNotExist()
                compose.onNode(candidate).performClick()
            } else {
                compose.waitUntilAtLeastOneExists(hasText("Waiting for the running turn", substring = true))
                compose.onNode(rollback).assertDoesNotExist()
                compose.runOnIdle {
                    runningFlag.set(false)
                    live.value = live.value.copy(chatStatus = "idle")
                }
            }

            compose.waitUntilAtLeastOneExists(rollback)
            compose.onNode(rollback).performClick()
            compose.onNodeWithText("native.txt", substring = true).assertIsDisplayed()
            assertTrue(posts.isEmpty())
            compose.onNodeWithText(ctx.getString(android.R.string.ok), ignoreCase = true).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { confirmationFinished.size == 1 }
            val posted = posts.single()
            assertEquals(turnId, posted.getString("turnId"))
            assertEquals("guard-for-head", posted.getString("expectedTurnId"))
            assertEquals("rollbackTurn", posted.getString("action"))
            assertTrue(posted.getBoolean("confirmFileRevert"))
            assertTrue(posted.getString("operationId").isNotBlank())
            if (multiple) assertEquals("input-b", posted.getString("messageId"))
            else assertFalse(posted.has("messageId"))
            assertEquals(if (multiple) listOf(turnQuery, turnQuery, pairQuery, pairQuery)
                else listOf(turnQuery, turnQuery, turnQuery), actionReads.toList())
            assertTrue(historyReads.isEmpty())
            if (paper) assertTrue(trace.toString(), trace.isEmpty()) else assertTrue(trace.isNotEmpty())
        } finally { GlassProbe.testTrace = previous }
    }

    private val resources = object : ChatResources {
        override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
        override fun camera() = ""
        override fun saveCamera(value: String) = Unit
        override fun thumbnail(url: String) = null
        override fun attachment(url: String): java.io.File = error("No attachments")
        override fun children() = emptyList<PocketModels.SessionItem>()
        override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No children")
    }
}
