package com.lumi.agentpocket

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.io.IOException

@OptIn(ExperimentalTestApi::class)
class AiStudioTurnConfirmationInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperInspectorRequiresFreshConfirmationForEditAndDelete() = verify(paper = true)
    @Test fun glassInspectorRequiresFreshConfirmationForEditAndDelete() = verify(paper = false)
    @Test fun paperSessionMenuKeepsFailureAfterSourceDisappears() = verifyTerminalReceiptInSessionMenu(paper = true)
    @Test fun glassSessionMenuKeepsFailureAfterSourceDisappears() = verifyTerminalReceiptInSessionMenu(paper = false)

    @Test fun paperMissingReceiptRequiresNewAuthorizedConfirmation() = verifyMissingReceipt(paper = true, accepted = false)
    @Test fun glassMissingReceiptRequiresNewAuthorizedConfirmation() = verifyMissingReceipt(paper = false, accepted = false)
    @Test fun paperAcceptedReceiptStaysPendingWhenLookupFindsNothing() = verifyMissingReceipt(paper = true, accepted = true)
    @Test fun glassAcceptedReceiptStaysPendingWhenLookupFindsNothing() = verifyMissingReceipt(paper = false, accepted = true)

    private fun verifyMissingReceipt(paper: Boolean, accepted: Boolean) {
        val live = mutableStateOf(state())
        val store = SessionTurnOperationStore()
        val key = SessionTurnOperationStore.Key("fixture", "token", SESSION_ID, "account")
        var operations = store.open(key)
        val continuity = mutableStateOf(ChatContinuity(operations))
        val posts = mutableListOf<JSONObject>()
        val reads = mutableListOf<String>()
        var finishFirstPost: (() -> Unit)? = null

        fun queued(request: JSONObject) = JSONObject().put("ok", true)
            .put("operationId", request.getString("operationId")).put("action", request.getString("action"))
            .put("turnIndex", request.getInt("turnIndex")).put("state", "queued")

        fun fail(status: Int, error: String): Nothing = throw PocketHttp.ApiError(status,
            JSONObject().put("ok", false).put("error", error))

        val client = AndroidTestRemoteTurnClient { method, path, body ->
            when (method) {
                "POST" -> {
                    assertEquals("/api/agents/sessions/aistudio%3Afixture/turn-action", path)
                    posts.add(requireNotNull(body))
                    if (!accepted && posts.size == 1) fail(503, "SESSION_WRITES_HELD")
                    queued(body)
                }
                "GET" -> {
                    assertNull(body)
                    reads.add(path)
                    when (reads.size) {
                        1 -> if (accepted) JSONObject().put("ok", true)
                            .put("operationId", posts.single().getString("operationId"))
                            .put("receiptState", "completed").put("result", queued(posts.single()))
                        else fail(404, "NOT_FOUND")
                        2 -> if (accepted) fail(404, "OPERATION_NOT_FOUND") else fail(503, "OPERATION_NOT_FOUND")
                        else -> fail(404, "OPERATION_NOT_FOUND")
                    }
                }
                else -> error(method)
            }
        }
        val registry = androidTestRegistryFor(
            platformId = "aistudio",
            extPolicy = androidTestRemoteTurnPolicy(
                onSubmit = { req, done ->
                    val receipt = client.submit(req)
                    if (posts.size == 1) finishFirstPost = { done(receipt) } else done(receipt)
                },
                onReadReceipt = { req, done -> done(client.readReceipt(req)) },
            ),
        )
        val dispatch: PocketDispatch = { intent ->
            when (intent) {
                is PocketIntent.SessionMenu -> continuity.value.showHeaderMenu.value = intent.open
                else -> Unit
            }
            true
        }
        val glassHits = CopyOnWriteArrayList<String>()
        val previousTrace = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { glassHits.add(it) }
        try {
            compose.setContent {
                val input = live.value
                val projection = remember(input) { input.chatProjection() }
                CompositionLocalProvider(
                    LocalChatPlatformRegistry provides registry,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true
                ) {
                    AgentPocketTheme(false) { NativeChatScreen(projection, resources, continuity.value, dispatch, paper) }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val title = context.getString(R.string.remote_turn_view_action, label(RemoteTurnAction.DELETE.label))
            val reselect = button(R.string.remote_turn_reselect)
            val check = button(R.string.remote_turn_check_receipt)
            val confirm = compose.onNode(hasText(label(R.string.chat_confirm_delete)) and hasClickAction())
            fun openDetails() = compose.onNodeWithText("Original message", useUnmergedTree = true)
                .performTouchInput { click() }
            fun openReceipt() {
                compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
                compose.onNodeWithText(title).performScrollTo().performClick()
            }

            openDetails()
            button(RemoteTurnAction.DELETE.label).performClick()
            compose.runOnIdle { assertTrue(posts.isEmpty()) }
            confirm.performClick()
            val original = compose.runOnIdle { posts.single().getString("operationId") }
            val reference = context.getString(R.string.remote_turn_operation_id, original)
            button(R.string.remote_turn_close).performClick()
            compose.runOnIdle {
                store.leave(key, operations)
                operations = store.open(key)
                continuity.value = ChatContinuity(operations)
                live.value = state(writable = false)
            }
            openReceipt()
            compose.onNodeWithText(reference).assertIsDisplayed()
            check.assertIsNotEnabled().performTouchInput { click() }
            compose.runOnIdle {
                assertEquals(1, posts.size)
                assertTrue(reads.isEmpty())
                requireNotNull(finishFirstPost).invoke()
            }

            check.assertIsEnabled().performClick()
            if (accepted) {
                button(R.string.remote_turn_queued).assertIsDisplayed()
                check.performClick()
                button(R.string.remote_turn_receipt_previously_accepted).assertIsDisplayed()
                button(R.string.remote_turn_queued).assertIsDisplayed()
                reselect.assertDoesNotExist()
                compose.runOnIdle { live.value = state() }
                button(R.string.remote_turn_close).performClick()
                openDetails()
                button(RemoteTurnAction.DELETE.label).assertDoesNotExist()
                compose.onNodeWithText(title).performClick()
                compose.onNodeWithText(reference).assertIsDisplayed()
                check.assertIsEnabled()
                compose.runOnIdle { assertEquals(1, posts.size) }
            } else {
                button(R.string.remote_turn_receipt_unconfirmed).assertIsDisplayed()
                reselect.assertDoesNotExist()
                check.performClick()
                button(R.string.remote_turn_receipt_unconfirmed).assertIsDisplayed()
                reselect.assertDoesNotExist()
                check.performClick()
                button(R.string.remote_turn_receipt_not_found).assertIsDisplayed()
                button(R.string.remote_turn_read_only).assertIsDisplayed()
                reselect.assertIsNotEnabled()
                compose.runOnIdle {
                    assertEquals(1, posts.size)
                    live.value = state()
                }

                reselect.assertIsEnabled().performClick()
                button(RemoteTurnAction.DELETE.label).performClick()
                confirm.assertIsEnabled()
                compose.runOnIdle { assertEquals(1, posts.size) }
                confirm.performClick()
                button(R.string.remote_turn_queued).assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(2, posts.size)
                    assertNotEquals(original, posts.last().getString("operationId"))
                }
            }
            compose.runOnIdle {
                assertEquals(List(if (accepted) 2 else 3) { "/api/operations/$original" }, reads)
            }
            if (paper) assertTrue(glassHits.toString(), glassHits.isEmpty())
        } finally {
            GlassProbe.testTrace = previousTrace
        }
    }

    private fun verifyTerminalReceiptInSessionMenu(paper: Boolean) {
        val live = mutableStateOf(state())
        val store = SessionTurnOperationStore()
        val key = SessionTurnOperationStore.Key("fixture", "token", SESSION_ID, "account")
        var operations = store.open(key)
        val continuity = mutableStateOf(ChatContinuity(operations))
        val posts = mutableListOf<JSONObject>()
        val reads = mutableListOf<String>()
        var finishRead: (() -> Unit)? = null
        val client = AndroidTestRemoteTurnClient { method, path, body ->
            when (method) {
                "POST" -> {
                    assertEquals("/api/agents/sessions/aistudio%3Afixture/turn-action", path)
                    posts.add(requireNotNull(body))
                    JSONObject(body.toString()).put("state", "queued")
                }
                "GET" -> {
                    assertNull(body)
                    reads.add(path)
                    JSONObject().put("operationId", path.substringAfterLast('/'))
                        .put("receiptState", "rejected").put("error", "STUDIO_TURN_CHANGED").put("httpStatus", 409)
                }
                else -> error("Unexpected HTTP method: $method")
            }
        }
        val registry = androidTestRegistryFor(
            platformId = "aistudio",
            extPolicy = androidTestRemoteTurnPolicy(
                onSubmit = { req, done -> done(client.submit(req)) },
                onReadReceipt = { req, done ->
                    val receipt = client.readReceipt(req)
                    finishRead = { done(receipt) }
                },
            ),
        )
        val dispatch: PocketDispatch = { intent ->
            when (intent) {
                is PocketIntent.SessionMenu -> continuity.value.showHeaderMenu.value = intent.open
                else -> Unit
            }
            true
        }
        compose.setContent {
            val input = live.value
            val projection = remember(input) { input.chatProjection() }
            CompositionLocalProvider(
                LocalChatPlatformRegistry provides registry,
                LocalPaperJournal provides paper,
                LocalReduceMotion provides true
            ) {
                AgentPocketTheme(false) { NativeChatScreen(projection, resources, continuity.value, dispatch, paper) }
            }
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val action = context.getString(R.string.remote_turn_view_action, label(RemoteTurnAction.DELETE.label))
        fun showMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        fun openReceipt() {
            showMenu()
            compose.onNodeWithText(action).performScrollTo().performClick()
        }

        compose.onNodeWithText("Original message", useUnmergedTree = true).performTouchInput { click() }
        button(RemoteTurnAction.DELETE.label).performClick()
        compose.onNode(hasText(label(R.string.chat_confirm_delete)) and hasClickAction()).performClick()
        button(R.string.remote_turn_queued).assertIsDisplayed()
        val id = compose.runOnIdle { posts.single().getString("operationId") }
        button(R.string.remote_turn_close).performClick()
        compose.runOnIdle {
            live.value = state(writable = false).copy(mapData = PocketModels.buildMapFromMessages(SESSION_ID, emptyList()))
            store.leave(key, operations)
            operations = store.open(key)
            continuity.value = ChatContinuity(operations)
        }
        openReceipt()
        button(R.string.remote_turn_check_receipt).performClick()
        button(R.string.remote_turn_close).performClick()
        compose.runOnIdle { requireNotNull(finishRead).invoke() }

        showMenu()
        compose.onNodeWithText(action).performScrollTo()
        button(R.string.remote_turn_failed).assertIsDisplayed()
        compose.onNodeWithText(action).performClick()
        val operation = context.getString(R.string.remote_turn_operation_id, id)
        compose.onNodeWithText(operation).assertIsDisplayed()
        button(R.string.remote_turn_changed).assertIsDisplayed()
        button(R.string.remote_turn_source_missing).assertIsDisplayed()
        button(R.string.remote_turn_reselect).assertIsNotEnabled()
        button(R.string.remote_turn_close).performClick()
        openReceipt()
        compose.onNodeWithText(operation).assertIsDisplayed()
        button(R.string.remote_turn_acknowledge).performClick()
        showMenu()
        compose.onNodeWithText(action).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("delete", posts.single().getString("action"))
            assertEquals(NATIVE_INDEX, posts.single().getInt("turnIndex"))
            assertEquals(listOf("/api/operations/$id"), reads)
        }
    }

    private fun verify(paper: Boolean) {
        val original = state()
        val live = mutableStateOf(original)
        val continuity = mutableStateOf(ChatContinuity())
        val operations = mutableStateMapOf<Triple<String, String, RemoteTurnAction>, RemoteTurnConfirmation>()
        val showReceipts = mutableStateOf(false)
        val posts = mutableListOf<JSONObject>()
        val reads = mutableListOf<String>()
        var failRead = false
        val client = AndroidTestRemoteTurnClient { method, path, body ->
            if (method == "POST") {
                assertEquals("/api/agents/sessions/aistudio%3Afixture/turn-action", path)
                posts.add(requireNotNull(body))
                JSONObject(body.toString()).put("state", "queued")
            } else {
                assertEquals("GET", method)
                assertNull(body)
                reads.add(path)
                if (failRead) {
                    failRead = false
                    throw IOException("Fixture read interrupted")
                }
                val id = path.substringAfterLast('/')
                val post = posts.single { it.getString("operationId") == id }
                JSONObject().put("operationId", id).put("receiptState", "completed")
                    .put("result", JSONObject(post.toString()).put("state", "queued"))
            }
        }
        val registry = androidTestRegistryFor(
            platformId = "aistudio",
            extPolicy = androidTestRemoteTurnPolicy(
                onSubmit = { req, done -> done(client.submit(req)) },
                onReadReceipt = { req, done -> done(client.readReceipt(req)) },
            ),
        )
        val actions = ChatPortActions.fromDispatch { true }
        val hits = CopyOnWriteArrayList<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                val host = live.value
                val currentContinuity = continuity.value
                val panels = remember(currentContinuity) { ChatPanelState(operations) }
                val projection = remember(host) { host.chatProjection() }
                val orchestrator = requireNotNull(rememberChatPortOrchestrator(
                    state = projection, resources = resources, continuity = currentContinuity,
                    actions = actions, imeVisible = false
                ))
                CompositionLocalProvider(
                    LocalChatPlatformRegistry provides registry,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true
                ) {
                    MaterialTheme {
                        val controller = rememberChatScreenController(projection, orchestrator, panels)
                        TextButton(onClick = { showReceipts.value = true }) { Text("Session receipt menu") }
                        DropdownMenu(expanded = showReceipts.value, onDismissRequest = { showReceipts.value = false }) {
                            NativeRemoteTurnReceiptMenuItems(controller) { showReceipts.value = false }
                        }
                        NativeTurnInspector(controller, resources, paper)
                    }
                }
            }

            select(continuity.value, live.value, RemoteTurnAction.DELETE)
            val delete = compose.onNode(hasText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.chat_confirm_delete)) and hasClickAction()).assertIsEnabled()
            compose.runOnIdle { live.value = state(body = "Different message at the same index") }
            delete.assertIsNotEnabled().performTouchInput { click() }
            button(R.string.remote_turn_changed).assertIsDisplayed()
            compose.runOnIdle { live.value = original }
            delete.assertIsNotEnabled().performTouchInput { click() }
            compose.runOnIdle { assertTrue(posts.isEmpty()) }
            button(R.string.common_cancel).performClick()

            select(continuity.value, live.value, RemoteTurnAction.EDIT)
            compose.onNode(hasSetTextAction()).performTextReplacement("Edited while waiting")
            val save = button(R.string.remote_turn_save).assertIsEnabled()
            compose.runOnIdle { live.value = state(writable = false) }
            save.assertIsNotEnabled().performTouchInput { click() }
            button(R.string.remote_turn_read_only).assertIsDisplayed()
            compose.runOnIdle { live.value = original }
            save.assertIsNotEnabled().performTouchInput { click() }
            compose.onNodeWithText("Edited while waiting").assertExists()
            compose.runOnIdle { assertTrue(posts.isEmpty()) }
            button(R.string.common_cancel).performClick()

            select(continuity.value, live.value, RemoteTurnAction.EDIT)
            compose.onNode(hasSetTextAction()).performTextReplacement("Confirmed edit")
            save.assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 5_000) { posts.size == 1 }
            button(R.string.remote_turn_queued).assertIsDisplayed()
            button(R.string.remote_turn_reselect).assertDoesNotExist()
            button(R.string.remote_turn_check_receipt).performClick()
            button(R.string.remote_turn_queued).assertIsDisplayed()
            button(R.string.remote_turn_completed).assertDoesNotExist()
            button(R.string.remote_turn_close).performClick()

            select(continuity.value, live.value, RemoteTurnAction.DELETE)
            delete.assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 5_000) { posts.size == 2 }
            compose.runOnIdle {
                assertEquals(listOf("edit", "delete"), posts.map { it.getString("action") })
                assertEquals(listOf(NATIVE_INDEX, NATIVE_INDEX), posts.map { it.getInt("turnIndex") })
                assertEquals("Confirmed edit", posts[0].getString("text"))
                assertFalse(posts[1].has("text"))
                assertEquals(listOf("/api/operations/${posts[0].getString("operationId")}"), reads)
                assertEquals(2, posts.map { it.getString("operationId") }.toSet().size)
                if (paper) assertTrue(hits.toString(), hits.isEmpty()) else assertTrue(hits.isNotEmpty())
            }
            button(R.string.remote_turn_close).performClick()
            val editId = compose.runOnIdle { posts[0].getString("operationId") }
            compose.runOnIdle {
                live.value = state(writable = false).copy(mapData = PocketModels.buildMapFromMessages(SESSION_ID, emptyList()))
                continuity.value = ChatContinuity()
                failRead = true
            }
            compose.onNodeWithText("Session receipt menu").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val editStatus = context.getString(R.string.remote_turn_view_action, label(RemoteTurnAction.EDIT.label))
            compose.onNodeWithText(editStatus).performClick()
            val operation = context.getString(R.string.remote_turn_operation_id, editId)
            compose.onNodeWithText(operation).assertIsDisplayed()
            compose.onNodeWithText("Confirmed edit").assertExists()
            button(R.string.remote_turn_check_receipt).performClick()
            button(R.string.remote_turn_receipt_unconfirmed).assertIsDisplayed()
            button(R.string.remote_turn_check_receipt).performClick()
            button(R.string.remote_turn_receipt_unconfirmed).assertDoesNotExist()
            button(R.string.remote_turn_queued).assertIsDisplayed()
            button(R.string.remote_turn_reselect).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(2, posts.size)
                assertEquals(List(3) { "/api/operations/$editId" }, reads)
            }
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    private fun select(continuity: ChatContinuity, state: AgentPocketUiState, action: RemoteTurnAction) {
        compose.runOnIdle {
            continuity.turnInspectorSelection.value =
                TurnInspectorSelection.from(SESSION_ID, state.mapData.turns.single())
        }
        compose.waitUntilAtLeastOneExists(hasText(label(action.label)) and hasClickAction())
        button(action.label).performClick()
    }

    private fun button(resource: Int) = compose.onNode(hasText(label(resource)))

    private fun label(resource: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(resource)

    private fun state(body: String = "Original message", writable: Boolean = true) = AgentPocketUiState(
        activeSession = PocketModels.SessionItem().apply {
            id = SESSION_ID
            agent = "aistudio"
            status = "idle"
            this.writable = writable
        },
        connMeta = PocketModels.ConnectionMeta().apply { online = true },
        mapData = PocketModels.buildMapFromMessages(SESSION_ID, listOf(
            JSONObject().put("id", "studio-same-index-id").put("role", "user").put("text", body)
                .put("createdAt", "2026-12-04T00:00:00Z").put("status", "final")
                .put("meta", JSONObject().put("turnIndex", NATIVE_INDEX)
                    .put("actions", JSONArray(listOf("edit", "delete"))))
        ))
    )

    private val resources = object : ChatResources {
        override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
        override fun camera() = ""
        override fun saveCamera(value: String) = Unit
        override fun thumbnail(url: String) = null
        override fun attachment(url: String): java.io.File = error("No attachment in fixture")
        override fun children() = emptyList<PocketModels.SessionItem>()
        override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No child in fixture")
    }

    private companion object {
        const val SESSION_ID = "aistudio:fixture"
        const val NATIVE_INDEX = 7
    }
}
