package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalTestApi::class)
class StreamHostFloorInteractionTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun paperInspectorRetriesRefreshesAndConfirmsRollback() = verifyTurnActions(paper = true)
    @Test fun glassInspectorRetriesRefreshesAndConfirmsRollback() = verifyTurnActions(paper = false)
    @Test fun paperInspectorKeepsReceiptAndRecallUnderPolicy() = verifyRecall(paper = true)
    @Test fun glassInspectorKeepsReceiptAndRecallUnderPolicy() = verifyRecall(paper = false)
    @Test fun paperStreamKeepsReceiptAndApprovalUnderPolicy() = verifyStreamNotices(paper = true)
    @Test fun glassStreamKeepsReceiptAndApprovalUnderPolicy() = verifyStreamNotices(paper = false)

    @Test fun paperTopMenuRetriesAndRefreshesLiveCapabilities() = verifyTopMenu(paper = true)
    @Test fun glassTopMenuRetriesAndRefreshesLiveCapabilities() = verifyTopMenu(paper = false)
    @Test fun paperInspectorFollowsChangedReceipt() = verifyChangedReceipt(paper = true)
    @Test fun glassInspectorFollowsChangedReceipt() = verifyChangedReceipt(paper = false)

    @Test fun paperTurnPostDoesNotResumeAfterRevocationAndRemount() = verifyTurnPostRetry(paper = true, revoke = true)
    @Test fun glassTurnPostDoesNotResumeAfterRevocationAndRemount() = verifyTurnPostRetry(paper = false, revoke = true)
    @Test fun paperTurnPostCanRetryTheSameOperationAfterMissingReceipt() = verifyTurnPostRetry(paper = true, revoke = false)
    @Test fun glassTurnPostCanRetryTheSameOperationAfterMissingReceipt() = verifyTurnPostRetry(paper = false, revoke = false)

    @Test fun paperTopMenuExplainsFirstOfflineOpen() = verifyColdTopMenu(paper = true)
    @Test fun glassTopMenuExplainsFirstOfflineOpen() = verifyColdTopMenu(paper = false)
    @Test fun paperTurnReceiptSurvivesLeavingAndCreatingNewChatContinuity() = verifyReceiptAfterLeave(paper = true)
    @Test fun glassTurnReceiptSurvivesLeavingAndCreatingNewChatContinuity() = verifyReceiptAfterLeave(paper = false)

    @Test fun paperSessionMenuKeepsResendUntilNativeCompletion() =
        verifyResendLifecycle(paper = true, fromInspector = false, rejected = false)
    @Test fun glassSessionMenuKeepsFailedResendReachableAfterReentry() =
        verifyResendLifecycle(paper = false, fromInspector = false, rejected = true)
    @Test fun paperInspectorKeepsFailedResendReachableAfterReentry() =
        verifyResendLifecycle(paper = true, fromInspector = true, rejected = true)
    @Test fun glassInspectorKeepsResendUntilNativeCompletion() =
        verifyResendLifecycle(paper = false, fromInspector = true, rejected = false)

    private fun verifyResendLifecycle(paper: Boolean, fromInspector: Boolean, rejected: Boolean) = traceGlass(paper) {
        val action = if (fromInspector) TurnAction.editAndResend else TurnAction.retryTurn
        val message = turn("final")
        val live = mutableStateOf(state("idle", message = message))
        val store = SessionTurnOperationStore()
        val sessionKey = SessionTurnOperationStore.Key("host", "credential", SESSION_ID, "account")
        val sessionOperations = store.open(sessionKey)
        val continuity = mutableStateOf(ChatContinuity(sessionOperations).apply {
            if (fromInspector) turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, message)
        })
        val sent = CopyOnWriteArrayList<JSONObject>()
        val queries = CopyOnWriteArrayList<String>()
        val finished = CopyOnWriteArrayList<JSONObject>()
        val failure = "Fixture native turn rejected"
        fun child(state: String) = JSONObject().put("operationId", "ta-fixture-delivery")
            .put("sessionId", SESSION_ID).put("receiptState", state)
        val client = TurnActionClient { method, path, body ->
            when {
                method == "POST" -> {
                    sent.add(requireNotNull(body))
                    JSONObject().put("ok", true).put("sessionId", SESSION_ID)
                        .put("operationId", body.getString("operationId"))
                        .put("operation", child("queued"))
                }
                path.startsWith("/api/operations/") -> {
                    queries.add(path)
                    val wire = when (queries.size) {
                        1 -> "applied"
                        2 -> "queued"
                        else -> if (rejected) "rejected" else "completed"
                    }
                    JSONObject().put("ok", true).put("operationId", path.substringAfterLast('/'))
                        .put("sessionId", SESSION_ID)
                        .put("receiptState", if (wire == "rejected") "applied" else wire)
                        .put("result", JSONObject().put("sessionId", SESSION_ID)
                            .put("operation", child(wire).apply { if (wire == "rejected") put("message", failure) }))
                }
                else -> JSONObject("""{"expectedTurnId":"running-turn","turnActions":{
                    "${action.name}":{"supported":true,"available":true,"mode":"queue"}},
                    "input":{"messageId":"original-message","text":"Original input"}}""")
            }
        }
        val pack = packs(paper).second
        compose.setContent {
            WithPack(pack, paper) {
                MenuChat(
                    paper, live.value, continuity.value, continuity.value.turnActionConfirmation, client,
                    readCurrent = { signal(live.value) }, finished = { finished.add(it) }
                )
            }
        }

        fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        val check = hasText(label(R.string.turn_actions_check_receipt)) and isEnabled()
        val executing = hasText(label(R.string.turn_actions_receipt_executing))
        val previous = label(R.string.turn_actions_open_pending)
        fun checkReceipt(count: Int) {
            compose.onNode(check).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { queries.size == count }
        }
        fun openPrevious() {
            openMenu()
            compose.onNodeWithText(previous).performScrollTo().performClick()
        }

        if (!fromInspector) openMenu()
        val actionItem = hasText(label(action.label)) and hasClickAction() and isEnabled()
        compose.waitUntilAtLeastOneExists(actionItem)
        val button = compose.onNode(actionItem)
        if (!fromInspector) button.performScrollTo()
        button.performClick()
        if (action == TurnAction.editAndResend) {
            compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
        }
        compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_receipt_accepted)))
        assertEquals(action.name, sent.single().getString("action"))
        assertFalse(sent.single().getBoolean("revert"))
        checkReceipt(1)
        compose.waitUntilAtLeastOneExists(executing)
        checkReceipt(2)
        compose.waitUntilAtLeastOneExists(check)
        compose.onNode(executing).assertIsDisplayed()
        assertTrue(finished.isEmpty())

        if (rejected) {
            compose.onNodeWithText(label(R.string.common_close)).performClick()
            val otherKey = sessionKey.copy(sessionId = "codex:other")
            val other = store.open(otherKey)
            compose.runOnIdle {
                store.leave(sessionKey, sessionOperations)
                assertNull(other.gateway.current)
                continuity.value = ChatContinuity(other)
                live.value = state("idle").copy(activeSession = session().apply { id = otherKey.sessionId })
            }
            openMenu()
            compose.onNodeWithText(previous).assertDoesNotExist()
            compose.runOnIdle {
                continuity.value.showHeaderMenu.value = false
                store.leave(otherKey, other)
                val restored = store.open(sessionKey)
                assertSame(sessionOperations, restored)
                continuity.value = ChatContinuity(restored)
                live.value = state("idle").copy(activeSession = session(writable = false))
            }
            assertEquals(2, queries.size)
            openPrevious()
            compose.onNode(executing).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.turn_actions_read_only)).assertIsDisplayed()
            checkReceipt(3)
            compose.waitUntilAtLeastOneExists(hasText(failure))
            compose.onNodeWithText(label(R.string.common_close)).performClick()
            openPrevious()
            compose.onNodeWithText(failure).assertIsDisplayed()
            checkReceipt(4)
            compose.waitUntilAtLeastOneExists(check)
            compose.onNodeWithText(failure).assertIsDisplayed()
            assertTrue(finished.isEmpty())
        } else {
            checkReceipt(3)
            compose.waitUntil(timeoutMillis = 5_000) { finished.size == 1 }
            assertEquals("completed", finished.single().getJSONObject("operation").getString("receiptState"))
        }
        val operationId = sent.single().getString("operationId")
        assertEquals(List(if (rejected) 4 else 3) { "/api/operations/$operationId" }, queries.toList())
    }

    private fun verifyColdTopMenu(paper: Boolean) = traceGlass(paper) {
        val live = mutableStateOf(coldDirectoryChat("codex"))
        val continuity = ChatContinuity()
        val mount = mutableStateOf(0)
        val reads = AtomicInteger()
        val posts = AtomicInteger()
        val releaseRead = CountDownLatch(1)
        val client = TurnActionClient { method, target, _ ->
            if (method == "POST") posts.incrementAndGet()
            check(method == "GET" && target.endsWith("/turn-actions")) { "$method $target" }
            when (reads.incrementAndGet()) {
                1 -> {
                    check(releaseRead.await(15, TimeUnit.SECONDS))
                    snapshot("same-turn", available = true)
                }
                2 -> JSONObject().put("turnActions", JSONObject())
                else -> snapshot("same-turn", available = true)
            }
        }
        val customRegistry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(declaresGatewayTurnActions = true)))
        val pack = packs(paper).second
        compose.setContent {
            WithPack(pack, paper) {
                key(mount.value) {
                    val input = live.value
                    CompositionLocalProvider(LocalChatPlatformRegistry provides
                        if (input.activeSession?.agent == "survey") customRegistry else ChatPlatformRegistry.Native
                    ) {
                        MenuChat(paper, input, continuity, continuity.turnActionConfirmation,
                            client, readCurrent = { signal(live.value) })
                    }
                }
            }
        }

        val offline = hasText(label(R.string.turn_actions_offline))
        val readOnly = hasText(label(R.string.turn_actions_read_only))
        val rollback = hasText(label(R.string.turn_rollback))
        fun assertNoActions() {
            TurnAction.entries.forEach { action -> compose.onNodeWithText(label(action.label)).assertDoesNotExist() }
            compose.onNodeWithText(label(R.string.turn_actions_open_pending)).assertDoesNotExist()
        }
        fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        fun replaceChat(input: AgentPocketUiState) = compose.runOnIdle {
            continuity.showHeaderMenu.value = false
            live.value = input
            mount.value += 1
        }

        for (agent in listOf("codex", "antigravity", "lumi", "survey", "unknown", "aistudio")) {
            val disconnected = coldDirectoryChat(agent)
            requireNotNull(disconnected.activeSession).let {
                assertFalse(it.writable)
                assertEquals(setOf("read", "observe"), it.capabilities.toSet())
            }
            replaceChat(disconnected)
            openMenu()
            if (agent in setOf("unknown", "aistudio")) compose.onNode(offline).assertDoesNotExist()
            else compose.onNode(offline).performScrollTo().assertIsDisplayed()
            compose.onNode(readOnly).assertDoesNotExist()
            assertNoActions()
            assertEquals(0, reads.get())
            assertEquals(0, posts.get())
        }

        // A dedicated platform never reads generic actions, even with a stale directory flag.
        replaceChat(coldDirectoryChat("aistudio", online = true, writable = true))
        openMenu()
        assertNoActions()
        assertEquals(0, reads.get())

        replaceChat(coldDirectoryChat("codex"))
        openMenu()
        compose.onNode(offline).performScrollTo().assertIsDisplayed()
        try {
            compose.runOnIdle { live.value = live.value.copy(connMeta = connection(online = true)) }
            compose.waitUntil(timeoutMillis = 5_000) { reads.get() == 1 }
            compose.onNode(readOnly).performScrollTo().assertIsDisplayed()
            assertNoActions()
        } finally {
            releaseRead.countDown()
        }
        compose.waitUntilAtLeastOneExists(rollback and isNotEnabled())
        compose.onNode(readOnly).performScrollTo().assertIsDisplayed()
        compose.onNode(rollback and isNotEnabled()).performScrollTo().performTouchInput { click() }

        // Even an empty fresh gateway snapshot leaves the known platform's read-only explanation visible.
        compose.runOnIdle { live.value = live.value.copy(chatLoadedNonce = live.value.chatLoadedNonce + 1) }
        compose.waitUntil(timeoutMillis = 5_000) { reads.get() == 2 }
        compose.waitUntilDoesNotExist(rollback)
        compose.onNode(readOnly).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { live.value = coldDirectoryChat("codex", online = true, writable = true) }
        compose.waitUntilAtLeastOneExists(rollback and isEnabled())
        assertEquals(3, reads.get())
        assertEquals(0, posts.get())
        val confirm = hasText(label(android.R.string.ok), ignoreCase = true) and hasClickAction()
        compose.onNode(confirm).assertDoesNotExist()
        compose.onNode(rollback and isEnabled()).performScrollTo().performClick()
        compose.onNode(confirm).assertIsEnabled()
        assertEquals(0, posts.get())
    }

    private fun coldDirectoryChat(agent: String, online: Boolean = false, writable: Boolean = false): AgentPocketUiState {
        val id = if (agent == "codex") SESSION_ID else "$agent:stream-floor"
        val directory = JSONObject("""{"title":"Turn actions","status":"idle","capabilities":["read","observe"]}""")
            .put("id", id).put("agent", agent).put("writable", writable)
        if (writable) directory.getJSONArray("capabilities").put("send").put("turnActions")
        return state("idle").copy(
            activeSession = PocketModels.parseSession(directory, null),
            mapData = PocketModels.buildMapFromMessages(id, emptyList()),
            activeDraft = WorkbenchModels.SessionDraft(id, "existing draft"),
            connMeta = connection(online)
        )
    }

    private fun verifyReceiptAfterLeave(paper: Boolean) = traceGlass(paper) {
        val live = mutableStateOf(state("idle").copy(activeSession = session(capabilities = listOf("turnActions"))))
        val entered = mutableStateOf(true)
        val continuity = mutableStateOf(ChatContinuity())
        val confirmationState = TurnActionConfirmationState()
        val posts = CopyOnWriteArrayList<String>()
        val receiptReads = CopyOnWriteArrayList<String>()
        val releasePost = CountDownLatch(1)
        val client = TurnActionClient { method, target, body ->
            when {
                method == "POST" -> {
                    posts.add(requireNotNull(body).getString("operationId"))
                    check(releasePost.await(15, TimeUnit.SECONDS))
                    throw IOException("Fixture response lost after the request was sent")
                }
                target.startsWith("/api/operations/") -> {
                    receiptReads.add(target)
                    val response = JSONObject().put("operationId", target.substringAfterLast('/'))
                    if (receiptReads.size == 1) response.put("receiptState", "accepted")
                    else response.put("receiptState", "completed").put("result", JSONObject().put("rolledBack", true))
                }
                else -> snapshot("same-turn", available = true)
            }
        }
        val pack = packs(paper).second
        compose.setContent {
            WithPack(pack, paper) {
                if (entered.value) MenuChat(
                    paper, live.value, continuity.value, confirmationState, client,
                    readCurrent = { if (entered.value) signal(live.value) else null }
                )
            }
        }
        fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        fun reopenReceipt() {
            openMenu()
            compose.onNodeWithText(label(R.string.turn_actions_open_pending)).performScrollTo().performClick()
        }
        val rollback = hasText(label(R.string.turn_rollback)) and isEnabled() and hasClickAction()
        val checkReceipt = hasText(label(R.string.turn_actions_check_receipt)) and isEnabled()
        openMenu()
        compose.waitUntilAtLeastOneExists(rollback)
        compose.onNode(rollback).performScrollTo().performClick()
        try {
            compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { posts.size == 1 }
            compose.runOnIdle {
                confirmationState.onLeaveSession()
                entered.value = false
            }
            compose.onNode(rollback).assertDoesNotExist()
        } finally {
            releasePost.countDown()
        }

        compose.runOnIdle {
            continuity.value = ChatContinuity()
            live.value = live.value.copy(activeSession = session(writable = false))
            entered.value = true
        }
        assertEquals(1, posts.size)
        assertTrue(receiptReads.isEmpty())
        val reference = context.getString(R.string.turn_actions_operation_reference, posts.single())
        reopenReceipt()
        compose.onNodeWithText(reference).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.turn_actions_read_only)).assertIsDisplayed()
        compose.waitUntilAtLeastOneExists(checkReceipt)
        compose.onNode(checkReceipt).performClick()
        val accepted = hasText(label(R.string.turn_actions_receipt_accepted))
        compose.waitUntilAtLeastOneExists(accepted)
        compose.onNodeWithText(label(R.string.common_close)).performClick()

        compose.runOnIdle { live.value = live.value.copy(activeSession = session(capabilities = listOf("turnActions"))) }
        openMenu()
        compose.waitUntilAtLeastOneExists(rollback)
        compose.onNode(rollback).performScrollTo().performClick()
        compose.onNode(accepted).assertIsDisplayed()
        compose.onNodeWithText(reference).assertIsDisplayed()
        assertEquals(1, receiptReads.size)
        compose.onNode(checkReceipt).performClick()
        compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_receipt_completed)))
        assertEquals(listOf("/api/operations/${posts.single()}", "/api/operations/${posts.single()}"), receiptReads.toList())
    }

    @Composable
    private fun MenuChat(
        paper: Boolean,
        live: AgentPocketUiState,
        continuity: ChatContinuity,
        confirmationState: TurnActionConfirmationState,
        client: TurnActionClient,
        readCurrent: () -> TurnActionRefreshSignal?,
        finished: (JSONObject) -> Unit = { fail("This fixture observes the receipt in its original session") }
    ) {
        ProvideTurnActions(
            requireNotNull(live.activeSession).id, client, night = false, palette = "mint",
            refreshSignal = signal(live), readCurrentRefresh = readCurrent,
            confirmationState = confirmationState,
            finished = finished
        ) {
            NativeChatScreen(
                state = live.chatProjection(), resources = resources, continuity = continuity,
                dispatch = { intent ->
                    if (intent is PocketIntent.SessionMenu) continuity.showHeaderMenu.value = intent.open
                    true
                },
                paper = paper
            )
        }
    }

    private fun verifyTurnPostRetry(paper: Boolean, revoke: Boolean) = traceGlass(paper) {
        val live = mutableStateOf(state(chatStatus = "idle"))
        val mount = mutableStateOf(0)
        val continuity = ChatContinuity()
        val requests = CopyOnWriteArrayList<String>()
        val receiptPaths = CopyOnWriteArrayList<String>()
        val completed = CopyOnWriteArrayList<JSONObject>()
        val releaseFirstPost = CountDownLatch(1)
        val client = TurnActionClient { method, target, body ->
            when {
                method == "POST" -> {
                    requests.add(requireNotNull(body).toString())
                    if (requests.size == 1) {
                        check(releaseFirstPost.await(15, TimeUnit.SECONDS))
                        throw IOException("Fixture reply was lost")
                    }
                    JSONObject().put("operationId", requireNotNull(body).getString("operationId")).put("rolledBack", true)
                }
                target.startsWith("/api/operations/") -> {
                    receiptPaths.add(target)
                    if (!revoke) throw PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
                    val reply = JSONObject().put("operationId", target.substringAfterLast('/'))
                    if (receiptPaths.size == 1) reply.put("receiptState", "accepted")
                    else reply.put("receiptState", "completed")
                        .put("result", JSONObject().put("rolledBack", true))
                }
                else -> snapshot("same-turn", available = true)
            }
        }

        val pack = packs(paper).second
        compose.setContent {
            WithPack(pack, paper) {
                val projection = live.value.chatProjection()
                key(mount.value) {
                    ProvideTurnActions(
                        SESSION_ID, client, night = false, palette = "mint",
                        refreshSignal = signal(live.value),
                        readCurrentRefresh = { signal(live.value) },
                        confirmationState = continuity.turnActionConfirmation,
                        finished = { completed.add(it) }
                    ) {
                        NativeChatScreen(
                            state = projection,
                            resources = resources,
                            continuity = continuity,
                            dispatch = { intent ->
                                if (intent is PocketIntent.SessionMenu) continuity.showHeaderMenu.value = intent.open
                                true
                            },
                            paper = paper
                        )
                    }
                }
            }
        }

        fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        val checkReceipt = label(R.string.turn_actions_check_receipt)
        val rollback = hasText(label(R.string.turn_rollback)) and isEnabled() and hasClickAction()
        openMenu()
        compose.waitUntilAtLeastOneExists(rollback)
        compose.onNode(rollback).performScrollTo().performClick()
        try {
            compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { requests.size == 1 }
            if (revoke) {
                compose.runOnIdle {
                    live.value = live.value.copy(activeSession = session(writable = false))
                    mount.value += 1
                }
                compose.onNodeWithText(label(R.string.turn_actions_read_only)).assertIsDisplayed()
            }
            compose.runOnIdle {
                live.value = live.value.copy(connMeta = connection(online = false))
                mount.value += 1
            }
            compose.onNodeWithText(label(R.string.turn_actions_offline)).assertIsDisplayed()
            assertEquals(1, requests.size)
        } finally {
            releaseFirstPost.countDown()
        }
        compose.waitUntilAtLeastOneExists(hasText(checkReceipt) and isNotEnabled())
        assertEquals(1, requests.size)
        assertTrue(receiptPaths.isEmpty())

        compose.runOnIdle { live.value = live.value.copy(connMeta = connection(online = true)) }
        compose.onNodeWithText(checkReceipt).assertIsEnabled().performClick()
        if (revoke) {
            compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_receipt_accepted)))
            assertEquals(1, requests.size)
            compose.onNodeWithText(label(R.string.common_close)).performClick()
            compose.runOnIdle {
                live.value = live.value.copy(activeSession = session())
                mount.value += 1
            }
            openMenu()
            compose.onNodeWithText(label(R.string.turn_actions_open_pending)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.turn_actions_previous_confirmation_expired)).assertIsDisplayed()
            compose.onNodeWithText(checkReceipt).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { completed.size == 1 }
            assertEquals(1, requests.size)
        } else {
            val retry = label(R.string.turn_actions_retry_same)
            compose.waitUntilAtLeastOneExists(hasText(retry) and isEnabled())
            assertEquals(1, requests.size)
            compose.onNodeWithText(retry).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { completed.size == 1 }
            assertEquals(2, requests.size)
            assertEquals(requests.first(), requests.last())
        }
        val original = JSONObject(requests.first()).getString("operationId")
        assertEquals(listOf("/api/operations/$original", "/api/operations/$original"), receiptPaths.toList())
        assertTrue(completed.single().getBoolean("rolledBack"))
    }

    private fun verifyTopMenu(paper: Boolean) = traceGlass(paper) {
        val live = mutableStateOf(state(chatStatus = "idle"))
        val continuity = ChatContinuity()
        val reads = AtomicInteger()
        val submissions = AtomicInteger()
        val releaseFailedRead = CountDownLatch(1)
        val reason = "Current connection cannot restore the session settings"
        val client = TurnActionClient { method, target, _ ->
            if (method == "POST") submissions.incrementAndGet()
            check(method == "GET" && target.endsWith("/turn-actions")) { "$method $target" }
            val read = reads.incrementAndGet()
            if (read == 2) {
                check(releaseFailedRead.await(15, TimeUnit.SECONDS))
                throw IOException("Fixture menu reread interrupted")
            }
            JSONObject().put("expectedTurnId", "same-turn")
                .put("turnActions", JSONObject().put("resetSession", JSONObject()
                    .put("supported", read != 7)
                    .put("available", read !in setOf(6, 7))
                    .put("reason", reason)))
        }
        val pack = packs(paper).second
        compose.setContent {
            WithPack(pack, paper) {
                val projection = live.value.chatProjection()
                ProvideTurnActions(
                    SESSION_ID, client, night = false, palette = "mint",
                    refreshSignal = projection.turnActionRefreshSignal(requireNotNull(projection.activeSession)),
                    readCurrentRefresh = { signal(live.value) },
                    finished = { fail("This fixture never confirms a reset") }
                ) {
                    NativeChatScreen(
                        state = projection,
                        resources = resources,
                        continuity = continuity,
                        dispatch = { intent ->
                            if (intent is PocketIntent.SessionMenu) continuity.showHeaderMenu.value = intent.open
                            true
                        },
                        paper = paper
                    )
                }
            }
        }

        val reset = label(R.string.turn_reset)
        val enabled = hasText(reset) and isEnabled() and hasClickAction()
        val disabled = hasText(reset) and isNotEnabled()
        fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
        fun assertDisabled() {
            compose.waitUntilAtLeastOneExists(disabled)
            compose.onNode(disabled).performScrollTo().performTouchInput { click() }
            compose.onNode(enabled).assertDoesNotExist()
            compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).assertDoesNotExist()
        }

        assertEquals(0, reads.get())
        openMenu()
        compose.waitUntilAtLeastOneExists(enabled)
        assertEquals(1, reads.get())

        compose.runOnIdle { continuity.showHeaderMenu.value = false }
        compose.waitUntilDoesNotExist(hasText(reset))
        try {
            openMenu()
            compose.waitUntil(timeoutMillis = 5_000) { reads.get() == 2 }
            assertDisabled()
        } finally {
            releaseFailedRead.countDown()
        }
        val retry = label(R.string.turn_actions_retry_load)
        compose.waitUntilAtLeastOneExists(hasText(retry))
        assertDisabled()
        compose.onNodeWithText(retry).performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(enabled)
        assertEquals(3, reads.get())

        // Disconnecting leaves the last-known action in place without another GET.
        compose.runOnIdle { live.value = live.value.copy(connMeta = connection(online = false)) }
        compose.onNodeWithText(label(R.string.turn_actions_offline)).performScrollTo().assertIsDisplayed()
        assertDisabled()
        assertEquals(3, reads.get())
        compose.runOnIdle { live.value = live.value.copy(connMeta = connection(online = true)) }
        compose.waitUntilAtLeastOneExists(enabled)
        assertEquals(4, reads.get())

        // A read-only projection may arrive before the gateway stops advertising availability.
        compose.runOnIdle { live.value = live.value.copy(activeSession = session(writable = false)) }
        compose.onNodeWithText(label(R.string.turn_actions_read_only)).performScrollTo().assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 5_000) { reads.get() == 5 }
        assertDisabled()
        compose.onNodeWithText(label(R.string.turn_actions_read_only)).performScrollTo().assertIsDisplayed()

        // The reverse order retains the precise gateway reason while the local projection is writable.
        compose.runOnIdle { live.value = live.value.copy(activeSession = session()) }
        compose.waitUntilAtLeastOneExists(hasText(reason, substring = true))
        assertDisabled()
        assertEquals(6, reads.get())
        compose.runOnIdle { live.value = live.value.copy(activeSession = session(capabilities = listOf("turnActions"))) }
        compose.waitUntil(timeoutMillis = 5_000) { reads.get() == 7 }
        compose.waitUntilDoesNotExist(hasText(reset))

        compose.runOnIdle { live.value = live.value.copy(activeSession = session()) }
        compose.waitUntilAtLeastOneExists(enabled)
        assertEquals(8, reads.get())
        compose.onNode(enabled).performScrollTo().performClick()
        val confirm = label(android.R.string.ok)
        compose.onNodeWithText(confirm, ignoreCase = true).assertIsEnabled()
        compose.runOnIdle { live.value = live.value.copy(activeSession = session(writable = false)) }
        compose.onNodeWithText(label(R.string.turn_actions_selection_expired)).assertIsDisplayed()
        compose.onNodeWithText(confirm, ignoreCase = true).assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { live.value = live.value.copy(activeSession = session()) }
        compose.onNodeWithText(confirm, ignoreCase = true).assertIsNotEnabled()
        assertEquals(0, submissions.get())
    }

    private fun verifyChangedReceipt(paper: Boolean) = traceGlass(paper) {
        val pack = packs(paper).second
        val receipt = turn("queued", "queued-op")
        val sibling = queued("other-op")
        val continuity = ChatContinuity().apply {
            turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, receipt)
        }
        val live = mutableStateOf(state(
            chatStatus = "running", canCancel = true, message = receipt,
            queue = listOf(queued(receipt.operationId), sibling)
        ))
        compose.setContent {
            WithPack(pack, paper) {
                Inspector(
                    paper, live.value, continuity,
                    poll = { fail("Inactive receipt was polled") },
                    recall = { _, _, _ -> fail("Inactive receipt was recalled") }
                )
            }
        }

        val recall = context.getString(R.string.chat_turn_recall_and_edit, receipt.reference)
        val checkReceipt = label(R.string.chat_turn_check_receipt)
        compose.waitUntilAtLeastOneExists(hasText(recall))

        // The queue list clears this operation before its bubble is reconciled.
        compose.runOnIdle { live.value = live.value.copy(queuedOperations = listOf(sibling)) }
        compose.onNodeWithText(recall).assertDoesNotExist()

        // The transport reconciles the optimistic message to a new message ID for the same operation.
        val failed = turn("failed", receipt.operationId).apply { id = "server-message" }
        compose.runOnIdle {
            live.value = state(chatStatus = "running", canCancel = true, message = failed, queue = listOf(sibling))
        }
        compose.waitUntilAtLeastOneExists(hasText(DreamColors.statusLabel("failed"), substring = true))
        compose.onNodeWithText(recall).assertDoesNotExist()
        compose.onNodeWithText(checkReceipt).assertDoesNotExist()
        compose.runOnIdle { assertNotNull(continuity.turnInspectorSelection.value) }

        compose.runOnIdle {
            live.value = state(chatStatus = "running", canCancel = true, queue = listOf(sibling))
        }
        compose.waitUntilDoesNotExist(hasText(DreamColors.statusLabel("failed"), substring = true))
        compose.runOnIdle { assertNull(continuity.turnInspectorSelection.value) }
    }

    private fun verifyTurnActions(paper: Boolean) = traceGlass(paper) {
        val (native, customized) = packs(paper)
        val activePack = mutableStateOf(native)
        val message = turn("final")
        val live = mutableStateOf(state(chatStatus = "running", message = message))
        val continuity = ChatContinuity().apply {
            turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, message)
        }
        val reads = AtomicInteger()
        val submitted = CopyOnWriteArrayList<JSONObject>()
        val completed = CopyOnWriteArrayList<JSONObject>()
        val client = TurnActionClient { method, target, body ->
            when (method) {
                "GET" -> {
                    assertTrue(target, target.endsWith("/turn-actions?messageId=original-message"))
                    when (reads.incrementAndGet()) {
                        1 -> throw IOException("Fixture read interrupted")
                        2 -> snapshot("running-turn", available = false)
                        4 -> throw IOException("Fixture inspector reread interrupted")
                        in 6..Int.MAX_VALUE -> snapshot("finished-turn", available = true, file = "replacement.txt")
                        else -> snapshot("finished-turn", available = true)
                    }
                }
                "POST" -> {
                    assertTrue(target, target.endsWith("/turn-actions"))
                    submitted.add(requireNotNull(body))
                    JSONObject().put("operationId", requireNotNull(body).getString("operationId")).put("rolledBack", true)
                }
                else -> error(method)
            }
        }
        compose.setContent {
            WithPack(activePack.value, paper) {
                ProvideTurnActions(SESSION_ID, client, night = false, palette = "mint", refreshSignal = signal(live.value),
                    finished = { completed.add(it) }) {
                    Inspector(paper, live.value, continuity)
                }
            }
        }

        val retry = label(R.string.turn_actions_retry_load)
        compose.waitUntilAtLeastOneExists(hasText(retry))
        assertEquals(1, reads.get())
        compose.onNodeWithText(retry).assertIsDisplayed().performClick()
        compose.waitUntilAtLeastOneExists(hasText(DISABLED_REASON, substring = true))
        assertEquals(2, reads.get())
        compose.runOnIdle { activePack.value = customized }

        val rollback = label(R.string.turn_rollback)
        val disabled = (hasText(rollback) or hasAnyDescendant(hasText(rollback))) and isNotEnabled()
        compose.onNode(disabled, useUnmergedTree = true).assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText(DISABLED_REASON, substring = true).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.turn_reset)).assertDoesNotExist()
        assertTrue(submitted.isEmpty())
        assertEquals(2, reads.get())

        compose.runOnIdle { live.value = live.value.copy(connMeta = connection(online = false)) }
        compose.onNodeWithText(label(R.string.turn_actions_offline)).assertIsDisplayed()
        compose.onNode(disabled, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(2, reads.get())

        // Reconnecting reads the finished turn while leaving the inspector open.
        compose.runOnIdle {
            live.value = live.value.copy(
                connMeta = connection(online = true), chatStatus = "idle", currentTurnId = "finished-turn"
            )
        }
        compose.waitUntilAtLeastOneExists(hasText(rollback) and hasClickAction())
        compose.onNodeWithText(DISABLED_REASON, substring = true).assertDoesNotExist()
        assertEquals(3, reads.get())

        fun selectRollback() {
            compose.waitUntilAtLeastOneExists(hasText(rollback) and hasClickAction())
            compose.onNode(hasText(rollback) and hasClickAction()).performClick()
            compose.onNodeWithText(context.getString(R.string.turn_confirm_rollback_files, 1)).assertIsDisplayed()
            assertTrue(submitted.isEmpty())
        }

        selectRollback()
        compose.onNodeWithText(label(android.R.string.cancel), ignoreCase = true).performClick()
        assertTrue(submitted.isEmpty())
        compose.runOnIdle { continuity.turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, message) }
        compose.waitUntilAtLeastOneExists(hasText(retry))
        compose.onNode(disabled, useUnmergedTree = true).assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).assertDoesNotExist()
        assertTrue(submitted.isEmpty())
        compose.onNodeWithText(retry).performClick()
        selectRollback()
        compose.onNodeWithText("notes.txt (modify)", substring = true).assertIsDisplayed()
        compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
        compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_rollback_plan_changed)))
        compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).assertIsNotEnabled()
        assertTrue(submitted.isEmpty())
        assertEquals(6, reads.get())

        compose.onNodeWithText(label(android.R.string.cancel), ignoreCase = true).performClick()
        compose.runOnIdle { continuity.turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, message) }
        selectRollback()
        compose.onNodeWithText("replacement.txt (modify)", substring = true).assertIsDisplayed()
        compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
        compose.waitUntil(timeoutMillis = 10_000) { completed.size == 1 }
        assertEquals(8, reads.get())
        val posted = submitted.single()
        assertEquals("rollbackTurn", posted.getString("action"))
        assertEquals("finished-turn", posted.getString("expectedTurnId"))
        assertEquals(message.id, posted.getString("messageId"))
        assertTrue(posted.getBoolean("confirmFileRevert"))
        assertTrue(posted.getString("operationId").isNotBlank())
        assertTrue(completed.single().getBoolean("rolledBack"))
        assertEquals(posted.getString("operationId"), completed.single().getString("operationId"))
    }

    private fun verifyRecall(paper: Boolean) = traceGlass(paper) {
        val customized = packs(paper).second
        val receipt = turn("queued", "queued-op")
        val continuity = ChatContinuity().apply {
            turnInspectorSelection.value = TurnInspectorSelection.from(SESSION_ID, receipt)
        }
        val live = mutableStateOf(state(chatStatus = "running", message = receipt))
        val polled = mutableListOf<String>()
        var recall: Pair<String?, String>? = null
        var onRestored: ((String) -> Unit)? = null
        compose.setContent {
            WithPack(customized, paper) {
                Inspector(paper, live.value, continuity,
                    poll = { polled.add(it) },
                    recall = { operation, text, restored ->
                        recall = operation to text
                        onRestored = restored
                    })
            }
        }

        val recallLabel = context.getString(R.string.chat_turn_recall_and_edit, receipt.reference)
        compose.onNodeWithText(recallLabel).assertDoesNotExist()
        compose.runOnIdle { live.value = state(chatStatus = "running", canCancel = true, message = receipt, queue = listOf(queued(receipt.operationId))) }
        compose.waitUntilAtLeastOneExists(hasText(recallLabel))

        // The receipt row precedes the action dock, which can also offer receipt inspection.
        compose.onAllNodes(hasText(label(R.string.chat_turn_check_receipt)) and hasClickAction())
            .onFirst().performClick()
        compose.runOnIdle {
            assertEquals(listOf(receipt.operationId), polled)
            assertNull(recall)
            assertNull(continuity.composerBanner.value)
        }
        compose.onNodeWithText(recallLabel).performClick()
        compose.runOnIdle {
            assertEquals(receipt.operationId to receipt.fullText, recall)
            assertNull(continuity.turnInspectorSelection.value)
            assertNull(continuity.composerBanner.value)
            assertEquals("existing draft", live.value.activeDraft.text)
            val restoredText = SessionSendController.mergeRecalledText(live.value.activeDraft.text, receipt.fullText)
            requireNotNull(onRestored).invoke(restoredText)
            val banner = requireNotNull(continuity.composerBanner.value)
            assertEquals(SESSION_ID, banner.sessionId)
            assertEquals(ComposerBannerKind.RE_EDIT, banner.kind)
            assertEquals("Original input\nexisting draft", banner.turn.fullText)
            assertEquals("cancelled", banner.turn.status)
        }
    }

    private fun verifyStreamNotices(paper: Boolean) = traceGlass(paper) {
        val (native, customized) = packs(paper)
        val activePack = mutableStateOf(native)
        val continuity = ChatContinuity()
        val history = PocketModels.buildMapFromMessages(SESSION_ID, listOf(
            record("question", "user", "Review this file"),
            record("approval", "assistant", "Waiting on access").put("meta",
                JSONObject("""{"phase":"commentary","approval":"pending"}""")),
            record("receipt", "user", "Queued follow-up").put("status", "queued")
                .put("operationId", "queued-op").put("reference", "Q-17"),
            record("reply", "assistant", "Review is ready").put("meta", JSONObject("""{"phase":"final_answer"}"""))
        ))
        compose.setContent {
            WithPack(activePack.value, paper) {
                Box(Modifier.fillMaxSize()) {
                    if (paper) JournalMessageStream(
                        onOpenOutline = {}, continuity = continuity, mapData = history, resources = resources,
                        agent = "codex", chatActive = false, nightMode = false, palette = "mint",
                        hasOlder = false, loadingHistory = false, loadingHistoryHint = "", justSentNonce = 0L,
                        chatOpenNonce = 1L, chatLoadedNonce = 1L, jumpTargetMessageId = null, jumpNonce = 0L,
                        pureReadingMode = false, streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                        onEdgeLevels = {}, topContentPadding = 0.dp, bottomContentPadding = 0.dp,
                        onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) }, onTurnTap = {}, onReEditTurn = {},
                        onQuoteTurn = {}, onViewProcess = {}, dispatchPackIntent = { false }, onImageTap = {}
                    ) else VerticalMarkdownStream(
                        onOpenOutline = {}, continuity = continuity, mapData = history, resources = resources,
                        agent = "codex", chatActive = false, nightMode = false, palette = "mint",
                        hasOlder = false, loadingHistory = false, loadingHistoryHint = "", justSentNonce = 0L,
                        chatOpenNonce = 1L, chatLoadedNonce = 1L, jumpTargetMessageId = null, jumpNonce = 0L,
                        streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                        onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) }, onTurnTap = {}, onReEditTurn = {},
                        onQuoteTurn = {}, onViewProcess = {}, dispatchPackIntent = { false }, onImageTap = {}
                    )
                }
            }
        }

        fun assertNotices() {
            compose.onNodeWithText("Review is ready", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("Q-17", substring = true, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.platform_badge_approval_pending), useUnmergedTree = true).assertIsDisplayed()
        }
        assertNotices()
        compose.runOnIdle { activePack.value = customized }
        assertNotices()
    }

    private fun record(id: String, role: String, text: String) = JSONObject().put("id", id).put("role", role)
        .put("text", text).put("createdAt", "2026-12-04T00:00:00Z").put("status", "final")

    @Composable
    private fun Inspector(
        paper: Boolean,
        state: AgentPocketUiState,
        continuity: ChatContinuity,
        poll: (String) -> Unit = {},
        recall: (String?, String, (String) -> Unit) -> Unit = { _, _, _ -> }
    ) {
        val projection = androidx.compose.runtime.remember(state) { state.chatProjection() }
        val actions = androidx.compose.runtime.remember(poll, recall) {
            ChatPortActions.fromDispatch { intent ->
                when (intent) {
                    is PocketIntent.PauseAndEditLastInput -> recall(intent.queuedOperationId, intent.fallbackText, intent.onRestored)
                    is PocketIntent.PollReceipt -> poll(intent.id)
                    else -> Unit
                }
                true
            }
        }
        val orchestrator = requireNotNull(rememberChatPortOrchestrator(
            state = projection, resources = resources, continuity = continuity,
            actions = actions, imeVisible = false, onImeDismissed = {}
        ))
        NativeTurnInspector(rememberChatScreenController(projection, orchestrator), resources, paper)
    }

    @Composable
    private fun WithPack(pack: PocketPack, paper: Boolean, content: @Composable () -> Unit) {
        MaterialTheme {
            CompositionLocalProvider(
                LocalPocketPack provides pack,
                LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                LocalPaperJournal provides paper,
                LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                LocalReduceMotion provides true,
                content = content
            )
        }
    }

    private fun packs(paper: Boolean): Pair<PocketPack, PocketPack> {
        val library = AndroidPocketPackLibrary(context)
        val skin = if (paper) "paper_journal" else "liquid_glass"
        val base = library.builtins().single { it.identity.baseSkin == skin }
        val files = PackArchive(base.archive).read()
        val manifest = JSONObject(files.getValue("manifest.json").decodeToString()).apply {
            remove("origin")
            put("id", "stream-floor-fixture")
            put("host", JSONObject("""{"abi":1,"optional":["stream.policy.v1"]}"""))
            put("streamPolicy", JSONObject("""{"form":"terminal","density":"compact","process":"capsule",
                "grouping":"compact","metadata":"leading","actions":"header","rhythm":"instant"}"""))
        }
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, contents) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(if (name == "manifest.json") manifest.toString().encodeToByteArray() else contents)
                zip.closeEntry()
            }
        }
        val customized = library.inspect(output.toByteArray())
        assertEquals(StreamPolicy.Form.TERMINAL, customized.streamPolicy.form)
        return base to customized
    }

    private fun state(
        chatStatus: String,
        canCancel: Boolean = false,
        message: PocketModels.TurnNode? = null,
        queue: List<QueuedOperationItem> = emptyList()
    ) = AgentPocketUiState(
        mapData = PocketModels.ConversationMapData().apply {
            sessionId = SESSION_ID
            if (message != null) turns.add(message)
        },
        queuedOperations = queue,
        chatStatus = chatStatus,
        currentTurnId = "running-turn",
        activeDraft = WorkbenchModels.SessionDraft(SESSION_ID, "existing draft"),
        activeSession = session(capabilities = if (canCancel) listOf("cancelQueued") else emptyList())
    )

    private fun connection(online: Boolean) = PocketModels.ConnectionMeta().apply { this.online = online }

    private fun session(writable: Boolean = true, capabilities: List<String> = emptyList()) =
        PocketModels.SessionItem().apply {
            id = SESSION_ID
            agent = "codex"
            status = "idle"
            this.writable = writable
            this.capabilities.addAll(capabilities)
        }

    private fun signal(state: AgentPocketUiState): TurnActionRefreshSignal =
        state.chatProjection().let { it.turnActionRefreshSignal(requireNotNull(it.activeSession)) }

    private fun turn(wireStatus: String, operation: String = "") = PocketModels.TurnNode().apply {
        id = "original-message"
        role = "user"
        fullText = "Original input"
        status = wireStatus
        operationId = operation
        reference = if (operation.isEmpty()) "" else "Q-17"
        createdAt = "2026-12-04T00:00:00Z"
    }

    private fun snapshot(turn: String, available: Boolean, file: String = "notes.txt") = JSONObject("""
        {"expectedTurnId":"$turn","input":{"messageId":"original-message","text":"Original input"},"turnActions":{
          "rollbackTurn":{"supported":true,"available":$available,"reason":"$DISABLED_REASON"},
          "resetSession":{"supported":true,"available":true}},
          "rollbackPreview":{"fileChanges":[{"path":"$file","action":"modify"}]}}
    """.trimIndent())

    private fun queued(op: String) = QueuedOperationItem(operationId = op, canCancel = true)

    private fun label(resource: Int) = context.getString(resource)

    private fun traceGlass(paper: Boolean, checks: () -> Unit) {
        val hits = CopyOnWriteArrayList<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            checks()
            compose.waitForIdle()
            if (paper) assertTrue(hits.toString(), hits.isEmpty()) else assertTrue(hits.isNotEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }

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
        const val SESSION_ID = "fixture:stream-floor"
        const val DISABLED_REASON = "Rollback waits for the current turn"
    }
}
