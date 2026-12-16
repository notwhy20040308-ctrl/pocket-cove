package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StreamProcessInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun processReaderRetriesTheOriginalHostMessageAfterAnInterruptedTrace() {
        val sessionId = "fixture:tools"
        val messageId = "ordinary"
        var reads = 0
        val source = object : ChatResources by streamResources {
            override suspend fun visibleTurnTools(messageId: String): TurnProcessDetail {
                assertEquals("ordinary", messageId)
                if (++reads == 1) throw java.io.IOException("Offline")
                return TurnProcessDetail("", listOf(LiveToolActivity("detail", "Recovered survey trace", "completed")))
            }
        }
        val initial = TurnProcessDetail("Read interrupted", readFailed = true, complete = false)
        val state = TurnProcessProjection(sessionId, initial, false, "mint", messageId, resources = source)
        compose.setContent {
            MaterialTheme { TurnProcessContent(state, rememberLazyListState(), "") }
        }
        val retry = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.turn_actions_retry_load)
        compose.onNodeWithText(retry).performClick()
        compose.onNodeWithText("Read interrupted").assertIsDisplayed()
        compose.onNodeWithText(retry).performClick()
        compose.onNodeWithText("Recovered survey trace", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, reads) }
    }

    @Test fun inlineCapsuleAndDetailUseTheSameThoughtAndHostToolRecords() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val header = context.getString(R.string.stream_tool_activity)
        val node = PocketModels.buildMapFromMessages("stream:check", listOf(
            JSONObject("""{"id":"observed","role":"assistant","status":"final","text":"Done",
                "meta":{"thoughts":"Depth at the western pier"}}""")
        )).turns.single()
        val trace = TurnProcessDetail("", listOf(LiveToolActivity("chart", "Open the harbour chart", "completed")))
        var requests = 0
        val resources = object : ChatResources by streamResources {
            override suspend fun visibleTurnTools(messageId: String): TurnProcessDetail {
                assertEquals(node.id, messageId)
                requests++
                if (requests == 1) throw java.io.IOException("First read interrupted")
                return trace
            }
        }
        var policy by mutableStateOf(StreamPolicy(process = StreamPolicy.Process.CAPSULE))
        var detail by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides true) {
                    val presentation = rememberStreamMessage(node, PlatformRendererRegistry.resolve("codex")).platform
                    Column {
                        if (detail) {
                            TurnProcessContent(
                                TurnProcessProjection("stream:check", trace, false, "mint", node.id, presentation.thoughts),
                                rememberLazyListState(), ""
                            )
                        } else {
                            StreamProcessContent(node, presentation, policy, "stream:check", resources, false, "mint",
                                detailReachable = true, onDetail = { detail = true })
                        }
                    }
                }
            }
        }

        compose.onNodeWithText("Open the harbour chart").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, requests) }
        compose.onNodeWithText(header).performClick()
        compose.onNodeWithText(context.getString(R.string.turn_actions_retry_load)).performClick()
        compose.onNodeWithText("Open the harbour chart").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, requests); policy = policy.copy(process = StreamPolicy.Process.INLINE) }
        compose.onNodeWithText("Depth at the western pier", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Open the harbour chart").assertIsDisplayed()
        compose.runOnIdle { policy = policy.copy(process = StreamPolicy.Process.DETAIL) }
        compose.onNodeWithText("Depth at the western pier", substring = true).assertDoesNotExist()
        compose.runOnIdle { detail = true }
        compose.onNodeWithText("Depth at the western pier", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Open the harbour chart", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun glassInlineRetriesARecordedEmptyThenPartialWireTrace() =
        exerciseWireTrace(StreamPolicy.Process.INLINE, paper = false)

    @Test fun paperCapsuleRetriesARecordedEmptyThenPartialWireTrace() =
        exerciseWireTrace(StreamPolicy.Process.CAPSULE, paper = true)

    @Test fun glassHostDetailRetriesARecordedEmptyThenPartialWireTrace() =
        exerciseWireTrace(StreamPolicy.Process.DETAIL, paper = false)

    @Test fun paperHostDetailRetriesARecordedEmptyThenPartialWireTrace() =
        exerciseWireTrace(StreamPolicy.Process.DETAIL, paper = true)

    @Test fun completeCacheIsScopedToTheSessionAndMessageAcrossReentry() = runBlocking {
        val queries = mutableListOf<Pair<String, String>>()
        fun scoped(session: String) = SessionTurnToolReads { message ->
            queries += session to message
            turnProcessDetail(session, message,
                JSONObject("""{"availability":"recorded","complete":true,"tools":[{"id":"step"}]}""")
                    .put("sessionId", session)
                    .put("messageId", message))
        }
        val original = scoped("codex:original")
        val other = scoped("codex:other")
        val first = original.read("reply")
        assertNotSame(first, other.read("reply"))
        assertNotSame(first, original.read("another-reply"))
        assertSame(first, original.read("reply"))
        assertEquals(listOf("codex:original" to "reply", "codex:other" to "reply", "codex:original" to "another-reply"), queries)
    }

    private fun exerciseWireTrace(process: StreamPolicy.Process, paper: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionId = "codex:wire-tools"
        val messageId = "station-reply"
        val previousTrace = GlassProbe.testTrace
        val glassHits = CopyOnWriteArrayList<String>()
        val data = PocketModels.buildMapFromMessages(sessionId, listOf(
            JSONObject("""{"id":"station-question","role":"user","status":"final","text":"Survey the station."}"""),
            JSONObject("""{"id":"$messageId","role":"assistant","status":"final","text":"The station survey is ready."}""")
        ))
        val projection = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = sessionId
                agent = "codex"
                displayTitle = "Station survey"
                status = "idle"
            },
            mapData = data,
            chatStatus = "idle",
        ).chatProjection()
        val continuity = ChatContinuity()
        val dispatch: PocketDispatch = { intent ->
            when (intent) {
                is PocketIntent.OpenProcess -> continuity.processTurn.value = intent.id
                PocketIntent.CloseProcess -> continuity.processTurn.value = null
                else -> Unit
            }
            true
        }
        val hostId = UUID.randomUUID().toString()
        val fixture = TurnToolsHttpFixture(sessionId, messageId)
        val store = PocketStore(context, hostId)
        try {
            store.put("net_mode", "lan")
            store.put("lan_base", fixture.baseUrl)
            val source = SessionChatResources(context, store, sessionId, "codex")
            val resources = object : ChatResources by streamResources {
                override suspend fun visibleTurnTools(messageId: String) = source.visibleTurnTools(messageId)
            }
            if (paper) GlassProbe.testTrace = GlassTrace { glassHits.add(it) }
            compose.setContent {
                CompositionLocalProvider(
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true,
                ) {
                    AgentPocketTheme(false) {
                        Box(Modifier.fillMaxSize()) {
                            NativeChatScreen(projection, resources, continuity, dispatch, paper)
                            continuity.processTurn.value?.let { id ->
                                var detail by remember(sessionId, id) { mutableStateOf<TurnProcessDetail?>(null) }
                                LaunchedEffect(sessionId, id) { detail = resources.visibleTurnTools(id) }
                                val state = TurnProcessProjection(sessionId, detail, false, "mint", id, resources = resources)
                                val close = { continuity.processTurn.value = null }
                                ProvideTurnProcessReading(sessionId, id) {
                                    TurnProcessPage(
                                        state = state,
                                        hostTheme = rememberTurnProcessHostTheme(
                                            night = state.night,
                                            palette = state.palette,
                                            surfaceProvider = BuiltInSkinsBootstrap.resolveProvider(
                                                if (paper) "paper_journal" else "liquid_glass",
                                            ),
                                        ),
                                        onClose = close,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            when (process) {
                StreamPolicy.Process.CAPSULE -> {
                    compose.runOnIdle { assertTrue(fixture.requests.isEmpty()) }
                    compose.onNodeWithText(context.getString(R.string.stream_tool_activity)).performClick()
                }
                StreamPolicy.Process.DETAIL -> {
                    compose.runOnIdle { assertTrue(fixture.requests.isEmpty()) }
                    compose.onNodeWithTag("stream-process-$sessionId:$messageId").performClick()
                }
                else -> Unit
            }
            val retry = compose.onNodeWithText(context.getString(R.string.turn_actions_retry_load))
            val unavailable = context.getString(R.string.aux_turn_tools_unavailable)
            val incomplete = context.getString(R.string.aux_turn_tools_incomplete)
            val partial = "Read the station map"
            val failure = context.getString(R.string.aux_tools_unreadable)
            awaitText(unavailable).assertIsDisplayed()
            retry.assertIsDisplayed()
            if (process == StreamPolicy.Process.CAPSULE) {
                val header = compose.onNodeWithText(context.getString(R.string.stream_tool_activity))
                header.performClick()
                retry.assertDoesNotExist()
                header.performClick()
            } else {
                retry.performClick()
            }
            awaitText(incomplete).assertIsDisplayed()
            retry.assertIsDisplayed().performClick()
            val partialRow = awaitText(partial, substring = true).assertIsDisplayed()
            retry.assertIsDisplayed().performClick()
            awaitText(unavailable).assertIsDisplayed()
            partialRow.assertIsDisplayed()
            retry.assertIsDisplayed().performClick()
            awaitText(failure).assertIsDisplayed()
            partialRow.assertIsDisplayed()
            retry.assertIsDisplayed().performClick()
            awaitText("Complete station record", substring = true).assertIsDisplayed()
            partialRow.assertIsDisplayed()
            retry.assertDoesNotExist()
            compose.onNodeWithText(failure).assertDoesNotExist()
            compose.runOnIdle { assertEquals(List(6) { fixture.target }, fixture.requests) }
            if (paper) assertTrue(glassHits.toString(), glassHits.isEmpty())
        } finally {
            GlassProbe.testTrace = previousTrace
            fixture.close()
            store.close()
            context.deleteDatabase(PairedHostRegistry.database(hostId))
        }
    }

    private fun awaitText(text: String, substring: Boolean = false): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithText(text, substring = substring, useUnmergedTree = true)
    }

    private class TurnToolsHttpFixture(sessionId: String, messageId: String) : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${server.localPort}"
        val target = "GET /api/agents/sessions/${URLEncoder.encode(sessionId, "UTF-8")}/messages?view=tools&messageId=$messageId"
        val requests = CopyOnWriteArrayList<String>()

        private val unavailable = """{"availability":"unavailable","complete":false,"tools":[]}"""
        private val responses = listOf(
            200 to unavailable,
            200 to """{"availability":"recorded","complete":false,"tools":[]}""",
            200 to """{"availability":"partial","complete":false,"tools":[
                {"id":"part","title":"Read the station map","status":"completed"}]}""",
            200 to unavailable,
            503 to """{"code":"TRACE_FIXTURE_UNAVAILABLE"}""",
            200 to """{"availability":"recorded","complete":true,"tools":[
                {"id":"part","title":"Read the station map","status":"completed"},
                {"id":"final","title":"Complete station record","status":"completed"}]}""",
        )
        private val worker = thread(name = "tool-trace-http-fixture", isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use { client ->
                    client.soTimeout = 4_000
                    val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val request = input.readLine()?.substringBeforeLast(" HTTP/").orEmpty()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val index = requests.size
                    requests += request
                    val (status, body) = responses.getOrNull(index)?.takeIf { request == target }
                        ?: (404 to """{"code":"UNEXPECTED_TOOL_REQUEST"}""")
                    val payload = JSONObject(body).put("sessionId", sessionId).put("messageId", messageId)
                        .toString().toByteArray(Charsets.UTF_8)
                    val reason = when (status) {
                        200 -> "OK"
                        503 -> "Service Unavailable"
                        else -> "Not Found"
                    }
                    client.getOutputStream().apply {
                        write(("HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        write(payload)
                        flush()
                    }
                }
            } catch (error: IOException) {
                if (!server.isClosed) throw error
            }
        }

        override fun close() {
            server.close()
            worker.join(4_000)
        }
    }
}

internal val streamResources = object : ChatResources {
    override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
    override fun camera() = ""
    override fun saveCamera(value: String) = Unit
    override fun thumbnail(url: String): android.graphics.Bitmap? = null
    override fun attachment(url: String): java.io.File = error("No attachments in the reading fixture")
    override fun children(): List<PocketModels.SessionItem> = emptyList()
    override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No child sessions")
}
