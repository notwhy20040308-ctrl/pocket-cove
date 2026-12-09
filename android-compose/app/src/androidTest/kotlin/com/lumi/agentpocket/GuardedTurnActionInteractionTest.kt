package com.lumi.agentpocket

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

@OptIn(ExperimentalTestApi::class)
class GuardedTurnActionInteractionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val testName = TestName()

    @Test fun paperLatestBecomesReadOnlyBeforeTheBody() = verify(paper = true, reply = false, scenario = Scenario.READ_ONLY)
    @Test fun glassReplyCannotWriteAfterWithdrawalAndRestore() = verify(paper = false, reply = true, scenario = Scenario.RESTORED)
    @Test fun paperReplyCannotWriteAfterLeavingAndReturning() = verify(paper = true, reply = true, scenario = Scenario.REENTERED)
    @Test fun glassLatestAlreadySentUsesItsOriginalReceiptAfterLeaving() = verify(paper = false, reply = false, scenario = Scenario.SENT)

    @Test fun glassLatestCannotReuseWriteAccessAfterOneFrameReadOnlyPulse() =
        verify(paper = false, reply = false, scenario = Scenario.READ_ONLY_PULSE)
    @Test fun paperNativeTurnCannotReuseAccessAfterOneFrameCapabilityPulse() =
        verify(paper = true, reply = true, scenario = Scenario.CAPABILITY_PULSE)

    private enum class Scenario { READ_ONLY, RESTORED, REENTERED, SENT, READ_ONLY_PULSE, CAPABILITY_PULSE }

    private fun verify(paper: Boolean, reply: Boolean, scenario: Scenario) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = UUID.randomUUID().toString()
        val gate = BodyGate()
        try {
            PocketStore(context, host).use { pocket ->
                Gateway(host, holdReply = scenario == Scenario.SENT).use { gateway ->
                    pocket.put("net_mode", "lan")
                    pocket.put("app_key", "guarded-turn-loopback")
                    pocket.put("lan_base", gateway.url)
                    val endpoints = PocketHttp.candidateEndpoints(pocket)
                    assertEquals(gateway.url, endpoints.first().baseUrl)
                    endpoints.forEach { PocketHttp.rememberGatewayId(pocket, it, host) }
                    val client = TurnActionClient(context, pocket)
                    val store = SessionTurnOperationStore()
                    val key = SessionTurnOperationStore.Key(host, "guarded-turn-loopback", SESSION, "account")
                    var operations = store.open(key)
                    val originalOperations = operations
                    val continuity = mutableStateOf(ChatContinuity(operations))
                    val live = PocketUiStatePublisher(chat())
                    val renderedWithoutPermission = AtomicInteger()
                    var revisionBeforePulse = 0L
                    var revisionAfterPulse = 0L
                    val finished = CopyOnWriteArrayList<JSONObject>()
                    fun signal(input: AgentPocketUiState): TurnActionRefreshSignal = input.chatProjection().let {
                        it.turnActionRefreshSignal(requireNotNull(it.activeSession))
                    }
                    compose.setContent {
                        val active by live.collectAsState()
                        val session = active.activeSession
                        if (session != null) {
                            SideEffect {
                                if (!session.writable || "turnActions" !in session.capabilities) renderedWithoutPermission.incrementAndGet()
                            }
                            val projection = active.chatProjection()
                            val view = continuity.value
                            CompositionLocalProvider(
                                LocalPaperJournal provides paper,
                                LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                                LocalReduceMotion provides true
                            ) {
                                AgentPocketTheme(false) {
                                    ProvideTurnActions(
                                        SESSION, client, false, "mint", signal(active),
                                        finished = { finished += it }, confirmationState = view.turnActionConfirmation,
                                        readCurrentRefresh = {
                                            if (scenario != Scenario.SENT) gate.beforeReadingLiveState()
                                            live.value.takeIf { it.activeSession != null }?.let(::signal)
                                        }
                                    ) {
                                        NativeChatScreen(projection, resources, view, { intent ->
                                            if (intent is PocketIntent.SessionMenu) view.showHeaderMenu.value = intent.open
                                            true
                                        }, paper)
                                    }
                                }
                            }
                        }
                    }

                    fun label(id: Int) = context.getString(id)
                    fun openMenu() = compose.onNodeWithContentDescription(label(R.string.chat_topbar_more_actions)).performClick()
                    fun chooseRollback() {
                        if (reply) {
                            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(REPLY))
                            compose.onNodeWithText(REPLY, useUnmergedTree = true).performTouchInput { click() }
                        } else openMenu()
                        val row = hasText(label(R.string.turn_rollback)) and hasClickAction() and isEnabled()
                        compose.waitUntilAtLeastOneExists(row)
                        if (reply) compose.onNode(row).performClick()
                        else compose.onNode(row).performScrollTo().performClick()
                        compose.onNodeWithText("plan.txt", substring = true).assertIsDisplayed()
                    }
                    fun confirm() = compose.onNodeWithText(label(android.R.string.ok), ignoreCase = true).performClick()
                    fun reenter() {
                        compose.runOnIdle {
                            store.leave(key, operations)
                            live.value = live.value.copy(activeSession = null)
                        }
                        compose.runOnIdle {
                            operations = store.open(key)
                            assertSame(originalOperations, operations)
                            continuity.value = ChatContinuity(operations)
                            live.value = chat(visit = 2)
                        }
                    }

                    chooseRollback()
                    val original = compose.runOnIdle { requireNotNull(operations.gateway.current) }
                    confirm()
                    try {
                        if (scenario == Scenario.SENT) {
                            compose.waitUntil(timeoutMillis = 10_000) { gateway.bodyReceived.count == 0L }
                        } else {
                            compose.waitUntil(timeoutMillis = 10_000) { gate.reached.count == 0L }
                            val query = ACTIONS + if (reply) "?turnId=$TURN" else ""
                            assertEquals(listOf(query, query), gateway.actionReads.toList())
                            if (reply) assertEquals(2, gateway.healthReads.get())
                            assertTrue(gateway.posts.isEmpty())
                        }
                        when (scenario) {
                            Scenario.READ_ONLY -> compose.runOnIdle { live.value = chat(writable = false) }
                            Scenario.RESTORED -> {
                                compose.runOnIdle { live.value = chat(writable = false) }
                                compose.onNodeWithText(label(R.string.turn_actions_read_only)).assertIsDisplayed()
                                compose.runOnIdle { assertTrue(original.expired) }
                                compose.runOnIdle { live.value = chat() }
                            }
                            Scenario.READ_ONLY_PULSE, Scenario.CAPABILITY_PULSE -> compose.runOnIdle {
                                val prior = live.value
                                revisionBeforePulse = prior.turnWriteRevision
                                live.value = if (scenario == Scenario.READ_ONLY_PULSE) chat(writable = false)
                                    else chat(turnActions = false)
                                live.value = prior
                                revisionAfterPulse = live.value.turnWriteRevision
                                assertEquals(0, renderedWithoutPermission.get())
                                gate.release.countDown()
                            }
                            Scenario.REENTERED, Scenario.SENT -> reenter()
                        }
                    } catch (failure: Throwable) {
                        throw AssertionError("Preparing body: reads=" + gateway.actionReads + ", health=" +
                            gateway.healthReads + ", writes=" + gateway.posts.size + ", expired=" + original.expired +
                            ", busy=" + original.busy + ", attempted=" + original.hasAttempt + ", error=" + original.error, failure)
                    } finally {
                        gate.release.countDown()
                        gateway.releaseReply.countDown()
                    }
                    compose.waitUntil(timeoutMillis = 10_000) { !original.busy }
                    assertTrue(original.expired)
                    if (scenario == Scenario.SENT || scenario == Scenario.REENTERED) {
                        openMenu()
                        compose.onNodeWithText(label(R.string.turn_actions_open_pending)).performScrollTo().performClick()
                    }
                    compose.onNodeWithText(context.getString(R.string.turn_actions_operation_reference, original.operationId))
                        .assertIsDisplayed()
                    compose.onNodeWithText(label(R.string.turn_actions_check_receipt)).assertIsEnabled().performClick()
                    if (scenario == Scenario.SENT) {
                        compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_receipt_completed)))
                        assertEquals(listOf(original.operationId), gateway.posts.map { it.getString("operationId") })
                    } else {
                        compose.waitUntilAtLeastOneExists(hasText(label(R.string.turn_actions_receipt_missing_reselect)))
                        assertTrue(gateway.posts.isEmpty())
                        assertEquals(0, gateway.bodyBytes.get())
                    }
                    assertEquals(listOf("/operations/${original.operationId}"), gateway.receiptReads.toList())

                    val pulse = scenario == Scenario.READ_ONLY_PULSE || scenario == Scenario.CAPABILITY_PULSE
                    if (pulse) {
                        assertTrue(revisionAfterPulse > revisionBeforePulse)
                        assertEquals(0, renderedWithoutPermission.get())
                    }
                    val bytesForOriginal = gateway.bodyBytes.get()
                    val postsBeforeFreshConfirmation = gateway.posts.size
                    if (scenario == Scenario.RESTORED || pulse) {
                        compose.onNodeWithText(label(R.string.common_close)).performClick()
                        chooseRollback()
                        val fresh = compose.runOnIdle { requireNotNull(operations.gateway.current).operationId }
                        assertNotEquals(original.operationId, fresh)
                        assertTrue(gateway.posts.isEmpty())
                        confirm()
                        compose.waitUntil(timeoutMillis = 10_000) { finished.size == 1 }
                        val sent = gateway.posts.single()
                        assertEquals(fresh, sent.getString("operationId"))
                        if (reply) assertEquals(TURN, sent.getString("turnId")) else assertFalse(sent.has("turnId"))
                        assertTrue(sent.getBoolean("confirmFileRevert"))
                    }
                    val trace = JSONObject().put("scenario", scenario.name).put("paper", paper)
                        .put("originalOperationId", original.operationId).put("expired", original.expired)
                        .put("bodyBytesBeforeFreshConfirmation", bytesForOriginal)
                        .put("postsBeforeFreshConfirmation", postsBeforeFreshConfirmation)
                        .put("revokedFrames", renderedWithoutPermission.get()).put("revBefore", revisionBeforePulse)
                        .put("revAfter", revisionAfterPulse)
                        .put("preflight", JSONArray(gateway.actionReads)).put("receiptReads", JSONArray(gateway.receiptReads))
                        .put("posts", JSONArray(gateway.posts)).put("finalBodyBytes", gateway.bodyBytes.get())
                    context.openFileOutput("paired-gateway-lifecycle-" + testName.methodName + ".json", 0)
                        .bufferedWriter().use { it.write(trace.toString(2)) }
                }
            }
        } finally {
            gate.release.countDown()
            context.deleteDatabase(PairedHostRegistry.database(host))
        }
    }

    private class BodyGate {
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val checks = AtomicInteger()

        fun beforeReadingLiveState() {
            val insideTransport = Thread.currentThread().stackTrace.any {
                it.className == PocketHttpExchange::class.java.name && it.methodName == "writeRequestBody"
            }
            if (insideTransport && checks.incrementAndGet() == 3) {
                reached.countDown()
                check(release.await(25, TimeUnit.SECONDS))
            }
        }
    }

    internal class Gateway(
        private val host: String,
        private val holdReply: Boolean,
        private val composerSessionId: String? = null,
        private val beforeActionRead: (Int) -> Unit = {},
        private val multipleInputs: Boolean = false,
        private val entry: String = "lan",
        private val actionReadReply: ((String) -> Pair<String, JSONObject>)? = null,
        private val actionPostReply: ((JSONObject) -> JSONObject)? = null
    ) : Closeable {
        private val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        val actionReads = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()
        val receiptReads = CopyOnWriteArrayList<String>()
        val posts = CopyOnWriteArrayList<JSONObject>()
        val healthReads = AtomicInteger()
        val bodyBytes = AtomicInteger()
        val releaseReply = CountDownLatch(1)
        val bodyReceived = CountDownLatch(1)
        private val worker = thread(isDaemon = true, name = "guarded-turn-loopback") {
            while (!socket.isClosed) {
                try {
                    socket.accept().use(::respond)
                } catch (_: IOException) {
                    // A stopped body or a deliberately lost response closes the connection.
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        private fun respond(client: Socket) {
            client.soTimeout = 12_000
            val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request = reader.readLine()?.substringBeforeLast(" HTTP/") ?: return
            val method = request.substringBefore(' ')
            val target = request.substringAfter(' ')
            var length = 0
            while (true) {
                val header = reader.readLine().orEmpty()
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            requests += request
            var status = "200 OK"
            val json = when {
                target == MobileWireRoutes.TRANSPORT_CAPABILITIES -> JSONObject().put("version", "m-v1").put("entry", entry)
                    .put("gatewayId", host).put("hops", JSONArray().put("gateway").apply {
                        if (entry == "tailscale") put("tailscale_edge")
                    })
                method == "GET" && target.contains("/health?readonly=1") -> {
                    healthReads.incrementAndGet()
                    JSONObject().put("app", "agent-pocket-gateway").put("version", "0.1.0-coordination.176")
                }
                method == "GET" && target.contains("/turn-actions") -> {
                    actionReads += target.substring(target.indexOf("/turn-actions"))
                    beforeActionRead(actionReads.size)
                    val provided = actionReadReply?.invoke(target)
                    if (provided != null) {
                        status = provided.first
                        provided.second
                    } else if (multipleInputs && !target.contains("messageId=")) {
                        JSONObject("""{"expectedTurnId":"signed-head","selection":{"status":"ambiguous","candidates":[
                            {"messageId":"input-other","turnId":"$TURN"},{"messageId":"input-a","turnId":"$TURN"}]}}""")
                    } else {
                        JSONObject("""{"expectedTurnId":"signed-head","input":{"messageId":"input-a","text":"Original"},
                            "turnActions":{"rollbackTurn":{"supported":true,"available":true,"mode":"native"},
                                "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"}},
                            "rollbackPreview":{"fileChanges":[{"path":"plan.txt","action":"modify"}]}}""")
                    }
                }
                method == "POST" && target.endsWith(ACTIONS) -> {
                    if (length <= 0) return
                    val chars = CharArray(length)
                    var offset = 0
                    while (offset < length) {
                        val count = reader.read(chars, offset, length - offset)
                        if (count < 0) return
                        bodyBytes.addAndGet(count)
                        offset += count
                    }
                    val body = JSONObject(String(chars))
                    posts += body
                    bodyReceived.countDown()
                    if (holdReply) {
                        releaseReply.await(25, TimeUnit.SECONDS)
                        return
                    }
                    actionPostReply?.invoke(body) ?: JSONObject().put("operationId", body.getString("operationId")).apply {
                        if (composerSessionId == null) put("rolledBack", true)
                        else put("operation", composerDelivery("queued"))
                    }
                }
                method == "GET" && target.contains("/operations/") -> {
                    val path = target.substring(target.indexOf("/operations/"))
                    receiptReads += path
                    val id = path.substringAfterLast('/')
                    if (posts.any { it.getString("operationId") == id }) {
                        val result = if (composerSessionId == null) JSONObject().put("rolledBack", true)
                        else JSONObject().put("operation", composerDelivery("completed"))
                        JSONObject().put("operationId", id).put("receiptState", "completed").put("result", result)
                    } else {
                        status = "404 Not Found"
                        JSONObject().put("code", "OPERATION_NOT_FOUND")
                    }
                }
                else -> {
                    status = "404 Not Found"
                    JSONObject()
                }
            }
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            val headers = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nX-Pocket-Gateway-Id: $host" +
                "\r\nX-Pocket-Transport-Version: m-v1\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            client.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
        }

        private fun composerDelivery(status: String) = JSONObject().put("operationId", "ta-composer-fixture")
            .put("sessionId", composerSessionId).put("receiptState", status)

        override fun close() {
            releaseReply.countDown()
            socket.close()
            worker.interrupt()
            worker.join(4_000)
        }
    }

    private fun chat(writable: Boolean = true, visit: Long = 1, turnActions: Boolean = true) = AgentPocketUiState(
        activeSession = PocketModels.SessionItem().apply {
            id = SESSION
            agent = "codex"
            this.writable = writable
            if (turnActions) capabilities.add("turnActions")
            status = "idle"
        },
        connMeta = PocketModels.ConnectionMeta().apply { online = true },
        chatStatus = "idle",
        chatOpenNonce = visit,
        currentTurnId = TURN,
        mapData = PocketModels.buildMapFromMessages(SESSION, listOf(
            JSONObject("""{"id":"reply","role":"assistant","turnId":"$TURN","status":"final",
                "text":"$REPLY","meta":{"phase":"final_answer"}}""")
        ))
    )

    private val resources = object : ChatResources {
        override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
        override fun camera() = ""
        override fun saveCamera(value: String) = Unit
        override fun thumbnail(url: String) = null
        override fun attachment(url: String): java.io.File = error("No attachments")
        override fun children() = emptyList<PocketModels.SessionItem>()
        override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No children")
    }

    private companion object {
        const val SESSION = "codex:guarded-wire"
        const val TURN = "ship-head"
        const val REPLY = "The native reply"
        const val ACTIONS = "/turn-actions"
    }
}
