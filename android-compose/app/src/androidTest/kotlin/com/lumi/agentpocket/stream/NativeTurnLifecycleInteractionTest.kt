package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

@OptIn(ExperimentalTestApi::class)
class NativeTurnLifecycleInteractionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val testName = TestName()

    @Test fun paperExitAndReentryInvalidateTheWaitingDelete() = exercise(paper = true, Scenario.LEAVE)
    @Test fun glassExitAndReentryInvalidateTheWaitingDelete() = exercise(paper = false, Scenario.LEAVE)
    @Test fun paperReadOnlyThenWritableInvalidatesTheWaitingDelete() = exercise(paper = true, Scenario.REVOKE)
    @Test fun glassActionWithdrawalThenRestoreInvalidatesTheWaitingDelete() = exercise(paper = false, Scenario.REVOKE)
    @Test fun paperLostReplyAfterBodyOnlyReadsTheOriginalReceipt() = exercise(paper = true, Scenario.LOST_REPLY)
    @Test fun glassLostReplyAfterBodyOnlyReadsTheOriginalReceipt() = exercise(paper = false, Scenario.LOST_REPLY)
    @Test fun switchingSkinsKeepsTheWaitingDeleteInTheSameVisit() = exercise(paper = false, Scenario.SKIN_SWITCH)
    @Test fun transientReadOnlyBeforeRecompositionStillInvalidatesTheWaitingDelete() =
        exercise(paper = false, Scenario.TRANSIENT_READ_ONLY)

    @Test fun paperSameFrameWritablePulseInvalidatesOpenDelete() = exercise(paper = true, Scenario.BEFORE_CONFIRM)
    @Test fun glassSameFrameEditGrantPulseInvalidatesOpenEdit() =
        exercise(paper = false, Scenario.BEFORE_CONFIRM, RemoteTurnAction.EDIT)
    @Test fun paperSameFrameSendGrantPulseBlocksTheFallbackWrite() = exercise(paper = true, Scenario.TRANSIENT_SEND)
    @Test fun glassSameObjectRowPulseBlocksAnEditWaitingOnItsProbe() =
        exercise(paper = false, Scenario.TRANSIENT_ROW, RemoteTurnAction.EDIT)
    @Test fun glassSameIdRetryKeepsOriginalProofDuringProbe() =
        exercise(paper = false, Scenario.RETRY, RemoteTurnAction.EDIT)

    private enum class Scenario {
        LEAVE, REVOKE, TRANSIENT_READ_ONLY, LOST_REPLY, SKIN_SWITCH, BEFORE_CONFIRM, TRANSIENT_SEND, TRANSIENT_ROW, RETRY
    }

    private fun exercise(paper: Boolean, scenario: Scenario, action: RemoteTurnAction = RemoteTurnAction.DELETE) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = UUID.randomUUID().toString()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            PocketStore(context, host).use { networkStore ->
                val gateProbe = when (scenario) {
                    Scenario.LOST_REPLY, Scenario.BEFORE_CONFIRM -> 0
                    Scenario.RETRY -> 2
                    else -> 1
                }
                Route("lan", host, gateProbe).use { primary ->
                    Route("tailscale", host, gateProbe = 0).use { alternate ->
                        networkStore.put("net_mode", "lan")
                        networkStore.put("app_key", PAIR_KEY)
                        networkStore.put("lan_base", primary.url)
                        networkStore.put("tailscale_base", alternate.url)
                        PocketHttp.candidateEndpoints(networkStore).forEach { PocketHttp.rememberGatewayId(networkStore, it, host) }
                        primary.failFirstProbe = scenario in setOf(Scenario.REVOKE, Scenario.TRANSIENT_SEND, Scenario.RETRY)
                        alternate.failFirstProbe = scenario == Scenario.RETRY
                        primary.dropPostReply = scenario == Scenario.LOST_REPLY

                        val live = PocketUiStatePublisher(chat(visit = 1))
                        val theme = mutableStateOf(paper)
                        val operations = SessionTurnOperationStore()
                        val sessionKey = SessionTurnOperationStore.Key(host, PAIR_KEY, SESSION, "fixture-account")
                        val studio = PocketStudioSettings(live, AiStudioController(context, networkStore, scope) {}) {}
                        val commands = CopyOnWriteArrayList<AiStudioTurnCommand>()
                        val receipts = CopyOnWriteArrayList<RemoteTurnReceipt>()
                        val reads = CopyOnWriteArrayList<RemoteTurnReceipt>()
                        val evidence = JSONObject().put("scenario", scenario.name).put("initialPaper", paper)
                        try {
                            compose.setContent {
                                val state by live.collectAsState()
                                if (state.activeSession == null) {
                                    Box {
                                        TextButton(onClick = { live.value = chat(visit = state.chatOpenNonce + 1L) }) {
                                            Text("Open fixture chat")
                                        }
                                    }
                                } else {
                                    val attached = remember(sessionKey) { operations.open(sessionKey) }
                                    DisposableEffect(attached) { onDispose { operations.leave(sessionKey, attached) } }
                                    val continuity = remember(attached, state.chatOpenNonce) { ChatContinuity(attached) }
                                    val projection = remember(state) { state.chatProjection() }
                                    val currentPaper = theme.value
                                    val dispatch: PocketDispatch = { intent ->
                                        when (intent) {
                                            PocketIntent.Back -> live.value = live.value.copy(activeSession = null)
                                            is PocketIntent.SessionMenu -> continuity.showHeaderMenu.value = intent.open
                                            is PocketIntent.PerformAiStudioTurnAction -> {
                                                commands.add(intent.command)
                                                studio.performAiStudioTurnAction(intent.command) { receipt ->
                                                    intent.onDone(receipt)
                                                    receipts.add(receipt)
                                                }
                                            }
                                            is PocketIntent.ReadAiStudioTurnReceipt -> studio.readAiStudioTurnReceipt(intent.command) { receipt ->
                                                intent.onDone(receipt)
                                                reads.add(receipt)
                                            }
                                            else -> Unit
                                        }
                                        true
                                    }
                                    key(currentPaper) {
                                        CompositionLocalProvider(
                                            LocalPaperJournal provides currentPaper,
                                            LocalChatSurfaces provides if (currentPaper) JournalChatSurfaces else GlassChatSurfaces,
                                            LocalReduceMotion provides true
                                        ) {
                                            AgentPocketTheme(false) {
                                                NativeChatScreen(projection, resources, continuity, dispatch, currentPaper)
                                            }
                                        }
                                    }
                                }
                            }

                            fun label(id: Int) = context.getString(id)
                            fun button(id: Int) = compose.onNodeWithText(label(id))
                            fun pickAction() {
                                button(action.label).performClick()
                                if (action == RemoteTurnAction.EDIT) {
                                    compose.onNode(hasSetTextAction()).performTextReplacement("Updated reply")
                                }
                            }
                            fun openAction() {
                                compose.onNodeWithText(MESSAGE, useUnmergedTree = true).performTouchInput { click() }
                                pickAction()
                            }
                            val confirmLabel = if (action == RemoteTurnAction.EDIT) R.string.remote_turn_save
                                else R.string.chat_confirm_delete
                            fun confirmButton() = compose.onNode(hasText(label(confirmLabel)) and hasClickAction())
                            fun confirmAction() = confirmButton().performClick()
                            fun openReceipt() {
                                compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
                                val title = context.getString(R.string.remote_turn_view_action, label(action.label))
                                compose.onNodeWithText(title).performScrollTo().performClick()
                            }
                            fun auditZeroWrites() {
                                assertEquals("First route should receive no POST", 0, primary.postRequests)
                                assertEquals("Fallback route should receive no POST", 0, alternate.postRequests)
                                assertTrue(primary.posts.isEmpty() && alternate.posts.isEmpty())
                            }

                            openAction()
                            auditZeroWrites()
                            if (scenario == Scenario.BEFORE_CONFIRM) {
                                compose.runOnIdle {
                                    val before = live.value
                                    val withdrawn = if (paper) chat(visit = 1, writable = false)
                                        else chat(visit = 1, allowEdit = false)
                                    live.value = withdrawn
                                    live.value = before
                                }
                                button(R.string.remote_turn_expired).assertIsDisplayed()
                                button(confirmLabel).assertIsNotEnabled().performTouchInput { click() }
                                auditZeroWrites()
                                assertTrue(commands.isEmpty())
                                button(R.string.remote_turn_reselect).performClick()
                                pickAction()
                                auditZeroWrites()
                                confirmAction()
                                compose.waitUntil(timeoutMillis = 10_000) { receipts.size == 1 }
                                button(R.string.remote_turn_queued).assertIsDisplayed()
                                val replacement = commands.single().operationId
                                assertEquals(listOf(replacement), primary.posts.toList())
                                assertEquals(0, alternate.postRequests)
                                evidence.put("replacementOperationId", replacement).put("passed", true)
                                return
                            }
                            confirmAction()
                            val original = commands.single()
                            val originalId = original.operationId
                            assertEquals(1L, original.authorization?.chatOpenNonce)
                            evidence.put("originalOperationId", originalId)
                            val reference = context.getString(R.string.remote_turn_operation_id, originalId)

                            if (scenario == Scenario.LOST_REPLY) {
                                compose.waitUntil(timeoutMillis = 10_000) { receipts.size == 1 }
                                button(R.string.remote_turn_unknown).assertIsDisplayed()
                                compose.onNodeWithText(reference).assertIsDisplayed()
                                button(R.string.remote_turn_check_receipt).performClick()
                                compose.waitUntil(timeoutMillis = 10_000) { reads.size == 1 }
                                button(R.string.remote_turn_receipt_may_arrive).assertIsDisplayed()
                                button(R.string.remote_turn_retry_request).assertDoesNotExist()
                                button(R.string.remote_turn_reselect).assertDoesNotExist()
                                assertEquals(listOf(originalId), primary.posts.toList())
                                assertEquals(1, primary.postRequests)
                                assertEquals(0, alternate.postRequests)
                                assertEquals(List(2) { originalId }, primary.receiptIds.toList())
                                assertEquals(1, commands.size)
                            } else {
                                if (scenario == Scenario.RETRY) {
                                    compose.waitUntil(timeoutMillis = 10_000) { receipts.size == 1 }
                                    assertEquals(RemoteTurnAdmission.NOT_FORWARDED, receipts.single().admission)
                                    button(R.string.remote_turn_retry_request).performClick()
                                    assertEquals(originalId, commands.last().operationId)
                                    assertSame(original.authorization, commands.last().authorization)
                                }
                                compose.waitUntil(timeoutMillis = 5_000) { primary.probeWaiting.count == 0L }
                                auditZeroWrites()
                                val priorAttempts = if (scenario == Scenario.RETRY) 2 else 1
                                assertEquals(priorAttempts - 1, receipts.size)
                                when (scenario) {
                                    Scenario.LEAVE -> {
                                        button(R.string.remote_turn_close).performClick()
                                        compose.onNodeWithContentDescription(label(R.string.common_back)).performClick()
                                        compose.onNodeWithText("Open fixture chat").performClick()
                                        assertEquals(2L, live.value.chatOpenNonce)
                                        assertEquals(RemoteTurnBlock.EXPIRED, original.authorization?.revokedReason)
                                    }
                                    Scenario.REVOKE -> {
                                        compose.runOnIdle {
                                            live.value = if (paper) chat(visit = 1, writable = false)
                                                else chat(visit = 1, allowDelete = false)
                                        }
                                        button(if (paper) R.string.remote_turn_read_only else R.string.remote_turn_withdrawn)
                                            .assertIsDisplayed()
                                        compose.runOnIdle { live.value = chat(visit = 1) }
                                        button(R.string.remote_turn_expired).assertIsDisplayed()
                                        assertEquals(if (paper) RemoteTurnBlock.READ_ONLY else RemoteTurnBlock.WITHDRAWN,
                                            original.authorization?.revokedReason)
                                    }
                                    Scenario.TRANSIENT_READ_ONLY -> {
                                        compose.runOnIdle {
                                            val initial = live.value
                                            live.value = chat(visit = 1, writable = false)
                                            live.value = initial
                                        }
                                        assertEquals(RemoteTurnBlock.READ_ONLY, original.authorization?.revokedReason)
                                    }
                                    Scenario.TRANSIENT_SEND, Scenario.RETRY -> {
                                        compose.runOnIdle {
                                            val before = live.value
                                            val withoutSend = chat(visit = 1).apply { activeSession?.capabilities?.remove("send") }
                                            live.value = withoutSend
                                            live.value = before
                                        }
                                        assertEquals(RemoteTurnBlock.WITHDRAWN, original.authorization?.revokedReason)
                                    }
                                    Scenario.TRANSIENT_ROW -> {
                                        compose.runOnIdle {
                                            val before = live.value
                                            val row = before.mapData.turns.single()
                                            row.fullText = "Replacement with the same native index"
                                            live.value = before
                                            row.fullText = MESSAGE
                                            live.value = before
                                        }
                                        assertEquals(RemoteTurnBlock.CHANGED, original.authorization?.revokedReason)
                                    }
                                    Scenario.SKIN_SWITCH -> {
                                        compose.runOnIdle {
                                            val before = live.value
                                            val more = chat(visit = 1)
                                            more.mapData.turns.add(0, PocketModels.TurnNode().apply {
                                                id = "older-page-row"
                                                role = "user"
                                                fullText = "Previously unloaded text"
                                            })
                                            live.value = before.copy(mapData = more.mapData, chatLoadedNonce = 2,
                                                nightMode = !before.nightMode, themePalette = "cream")
                                            theme.value = !paper
                                        }
                                        compose.onNodeWithText(reference).assertIsDisplayed()
                                        assertNull(original.authorization?.revokedReason)
                                    }
                                    Scenario.LOST_REPLY, Scenario.BEFORE_CONFIRM -> error("Handled above")
                                }
                                primary.releaseProbe()
                                compose.waitUntil(timeoutMillis = 10_000) { receipts.size == priorAttempts && primary.heldProbeReplied }
                                if (scenario == Scenario.SKIN_SWITCH) {
                                    assertEquals(RemoteTurnStatus.QUEUED, receipts.single().status)
                                    assertEquals(listOf(originalId), primary.posts.toList())
                                    assertTrue(alternate.posts.isEmpty())
                                } else {
                                    assertEquals(RemoteTurnReceipt.notSent, receipts.last())
                                    auditZeroWrites()
                                    if (scenario == Scenario.LEAVE) openReceipt()
                                    if (scenario != Scenario.RETRY) button(R.string.remote_turn_not_sent).assertIsDisplayed()
                                    compose.onNodeWithText(reference).assertIsDisplayed()
                                    button(R.string.remote_turn_check_receipt).performClick()
                                    compose.waitUntil(timeoutMillis = 10_000) { reads.size == 1 }
                                    button(R.string.remote_turn_receipt_not_found).assertIsDisplayed()
                                    assertEquals(listOf(originalId), primary.receiptIds.toList())
                                    auditZeroWrites()
                                    button(R.string.remote_turn_reselect).performClick()
                                    pickAction()
                                    auditZeroWrites()
                                    assertEquals(priorAttempts, commands.size)
                                    confirmAction()
                                    compose.waitUntil(timeoutMillis = 10_000) { receipts.size == priorAttempts + 1 }
                                    button(R.string.remote_turn_queued).assertIsDisplayed()
                                    val replacement = commands.last()
                                    assertNotEquals(originalId, replacement.operationId)
                                    assertEquals(live.value.chatOpenNonce, replacement.authorization?.chatOpenNonce)
                                    assertEquals(listOf(replacement.operationId), primary.posts.toList())
                                    assertTrue(alternate.posts.isEmpty())
                                    evidence.put("replacementOperationId", replacement.operationId)
                                }
                            }
                            evidence.put("passed", true)
                        } finally {
                            primary.releaseProbe()
                            evidence.put("primary", primary.evidence()).put("alternate", alternate.evidence())
                                .put("receipts", JSONArray(receipts.map { "${it.status.name}/${it.admission.name}" }))
                                .put("checks", JSONArray(reads.map { it.status.name }))
                            context.openFileOutput("paired-native-lifecycle-${testName.methodName}.json", 0)
                                .bufferedWriter().use { it.write(evidence.toString(2)) }
                        }
                    }
                }
            }
        } finally {
            scope.cancel()
            context.deleteDatabase(PairedHostRegistry.database(host))
        }
    }

    private class Route(private val entry: String, private val gateway: String, private val gateProbe: Int) : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}"
        val posts = CopyOnWriteArrayList<String>()
        val receiptIds = CopyOnWriteArrayList<String>()
        private val requests = CopyOnWriteArrayList<String>()
        val postRequests: Int get() = requests.count { it.startsWith("POST ") }
        val probeWaiting = CountDownLatch(1)
        private val permitProbe = CountDownLatch(1)
        @Volatile var failFirstProbe = false
        @Volatile var dropPostReply = false
        @Volatile var heldProbeReplied = false
            private set
        private var probeCount = 0
        private val worker = thread(isDaemon = true, name = "native-lifecycle-$entry") {
            while (!server.isClosed) {
                try {
                    server.accept().use(::respond)
                } catch (_: IOException) {
                    // Closing or timing out a client socket releases this request.
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        fun releaseProbe() = permitProbe.countDown()

        fun evidence() = JSONObject().put("requests", JSONArray(requests))
            .put("postOperationIds", JSONArray(posts)).put("receiptOperationIds", JSONArray(receiptIds))

        private fun respond(socket: Socket) {
            socket.soTimeout = 4000
            val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request = input.readLine()?.substringBeforeLast(" HTTP/") ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = input.readLine().orEmpty()
                if (line.isEmpty()) break
                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
            }
            requests.add(request)
            if (headers["x-pocket-app-key"] != PAIR_KEY) {
                send(socket, 403, JSONObject().put("error", "FORBIDDEN"))
                return
            }
            when {
                request == "GET " + MobileWireRoutes.TRANSPORT_CAPABILITIES -> {
                    val first = ++probeCount == 1
                    val blocked = probeCount == gateProbe
                    val status = if (first && failFirstProbe) 503 else 200
                    val hops = JSONArray().put("gateway").apply { if (entry == "tailscale") put("tailscale_edge") }
                    val data = if (status == 503) JSONObject().put("error", "TEMPORARY_FAILURE")
                    else JSONObject().put("version", "m-v1").put("entry", entry).put("gatewayId", gateway).put("hops", hops)
                    send(socket, status, data, blocked)
                    if (blocked) heldProbeReplied = true
                }
                request.startsWith("POST ") && request.endsWith("/turn-action") -> {
                    val length = requireNotNull(headers["content-length"]).toInt()
                    val chars = CharArray(length)
                    var offset = 0
                    while (offset < length) {
                        val count = input.read(chars, offset, length - offset)
                        if (count < 0) return
                        offset += count
                    }
                    val body = JSONObject(String(chars))
                    posts.add(body.getString("operationId"))
                    if (!dropPostReply) send(socket, 202, body.put("ok", true).put("state", "queued"))
                }
                request.startsWith("GET ") && "/operations/" in request -> {
                    receiptIds.add(request.substringAfterLast('/'))
                    send(socket, 404, JSONObject().put("ok", false).put("error", "OPERATION_NOT_FOUND"))
                }
                request == "GET /api/health?readonly=1" ->
                    send(socket, 200, JSONObject().put("app", "agent-pocket-gateway").put("gatewayId", gateway))
                else -> send(socket, 404, JSONObject().put("error", "NOT_FOUND"))
            }
        }

        private fun send(socket: Socket, status: Int, data: JSONObject, gate: Boolean = false) {
            val bytes = data.toString().toByteArray(Charsets.UTF_8)
            // Keep the real read active while the test changes the host state, without completing the JSON.
            val padding = if (gate) 200 else 0
            val head = "HTTP/1.1 $status Fixture\r\nContent-Type: application/json\r\nX-Pocket-Gateway-Id: $gateway" +
                "\r\nX-Pocket-Transport-Version: m-v1\r\nContent-Length: ${bytes.size + padding}\r\nConnection: close\r\n\r\n"
            val output = socket.getOutputStream()
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.flush()
            var opened = !gate
            if (gate) probeWaiting.countDown()
            repeat(padding) {
                if (!opened) opened = permitProbe.await(100, TimeUnit.MILLISECONDS)
                output.write(' '.code)
                if (!opened) output.flush()
            }
            if (!opened) throw IOException("Probe was never released")
            output.write(bytes)
            output.flush()
        }

        override fun close() {
            releaseProbe()
            server.close()
            worker.interrupt()
            worker.join(4000)
        }
    }

    private fun chat(visit: Long, writable: Boolean = true, allowDelete: Boolean = true, allowEdit: Boolean = true) = AgentPocketUiState(
        activeSession = PocketModels.SessionItem().apply {
            id = SESSION
            agent = "aistudio"
            status = "idle"
            this.writable = writable
            capabilities.addAll(listOf("read", "observe"))
            if (writable) capabilities.add("send")
        },
        chatOpenNonce = visit,
        connMeta = PocketModels.ConnectionMeta().apply { online = true },
        mapData = PocketModels.buildMapFromMessages(SESSION, listOf(
            JSONObject().put("id", "lifecycle-answer").put("role", "assistant").put("text", MESSAGE)
                .put("createdAt", "2026-12-04T00:00:00Z").put("status", "final")
                .put("meta", JSONObject().put("turnIndex", 7)
                    .put("actions", JSONArray(listOfNotNull("delete".takeIf { allowDelete }, "edit".takeIf { allowEdit }))))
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
        const val SESSION = "aistudio:lifecycle"
        const val MESSAGE = "Confirmed native reply"
        const val PAIR_KEY = "native-lifecycle-pair"
    }
}
