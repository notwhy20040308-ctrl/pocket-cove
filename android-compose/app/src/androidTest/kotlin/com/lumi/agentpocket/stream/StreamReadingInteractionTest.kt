package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class StreamReadingInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassReaderKeepsItsAnchorAsNewTextArrives() = exercise(paper = false)
    @Test fun paperReaderKeepsItsAnchorAsNewTextArrivesWithoutGlass() = exercise(paper = true)

    @Test fun glassStreamAppliesImportedPolicy() = exercise(paper = false, withPolicy = true)
    @Test fun paperStreamAppliesImportedPolicy() = exercise(paper = true, withPolicy = true)

    @Test fun glassDetailMovesCompletedProcessIntoNativeReader() = exerciseProcessModes(paper = false)
    @Test fun paperDetailMovesCompletedProcessIntoNativeReaderWithoutGlass() = exerciseProcessModes(paper = true)

    private fun exerciseProcessModes(paper: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val continuity = ChatContinuity()
        val sessionId = "fixture:local-process"
        val answer = "The merged survey is ready."
        val first = "The buoy moved overnight."
        val followUp = "Keep the original survey points."
        val second = "The charts now use the same coordinates."
        val approval = "Approval still visible."
        val receipt = "Receipt still visible."
        fun row(id: String, role: String, text: String, phase: String = "", status: String = "final",
            approvalState: String = "") = JSONObject().put("id", id).put("role", role).put("text", text)
            .put("status", status).put("createdAt", "2026-12-01T09:15:00Z")
            .put("meta", JSONObject().put("phase", phase).put("approval", approvalState))
        val earlier = List(8) { row("archive-$it", "system", "Archived survey stage $it.") }
        val data = PocketModels.buildMapFromMessages(sessionId, earlier + listOf(
            row("question", "user", "Compare the survey records."),
            row("first", "assistant", first, "commentary"),
            row("approval", "assistant", approval, "commentary", approvalState = "pending"),
            row("steer", "user", followUp),
            row("receipt", "user", receipt, status = "queued"),
            row("second", "assistant", second, "commentary"),
            row("answer", "assistant", answer, "final_answer"),
        ))
        var jumpId by mutableStateOf<String?>(null)
        var jumpNonce by mutableLongStateOf(0)
        var remoteTrace by mutableStateOf<TurnProcessDetail?>(null)
        val hits = CopyOnWriteArrayList<String>()
        val trace = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true
                ) {
                    MaterialTheme {
                        val onViewProcess: (PocketModels.TurnNode) -> Unit = { continuity.processTurn.value = it.id }
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                            if (paper) JournalMessageStream(
                                onOpenOutline = {}, continuity = continuity, mapData = data, resources = streamResources,
                                agent = "codex", chatActive = false, nightMode = false, palette = "mint",
                                hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                                justSentNonce = 0, chatOpenNonce = 1, chatLoadedNonce = 1,
                                jumpTargetMessageId = jumpId, jumpNonce = jumpNonce,
                                pureReadingMode = false,
                                streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                                topContentPadding = 10.dp, bottomContentPadding = 10.dp,
                                onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) },
                                onTurnTap = {}, onReEditTurn = {}, onQuoteTurn = {}, onViewProcess = onViewProcess,
                                onImageTap = {}, onEdgeLevels = {}
                            ) else VerticalMarkdownStream(
                                onOpenOutline = {}, continuity = continuity, mapData = data, resources = streamResources,
                                agent = "codex", chatActive = false, nightMode = false, palette = "mint",
                                hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                                justSentNonce = 0, chatOpenNonce = 1, chatLoadedNonce = 1,
                                jumpTargetMessageId = jumpId, jumpNonce = jumpNonce,
                                onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) },
                                onTurnTap = {}, onReEditTurn = {}, onQuoteTurn = {}, onViewProcess = onViewProcess,
                                onImageTap = {}
                            )
                            continuity.processTurn.value?.let { id ->
                                val process = TurnProcessProjection(
                                    sessionId, remoteTrace, false, "mint", id,
                                    processEntries = rememberStreamProcessEntries(continuity, id),
                                    resources = streamResources
                                )
                                val close = { continuity.processTurn.value = null }
                                ProvideTurnProcessReading(sessionId, id) {
                                    if (paper) PaperTurnProcessPage(process, onClose = close)
                                    else TurnProcessPage(process, onClose = close)
                                }
                            }
                        }
                    }
                }
            }

            fun assertMainRows(expanded: Boolean) {
                val visible = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()).order }
                for (id in listOf("first", "steer", "second")) assertEquals(id, expanded, id in visible)
                assertTrue(visible.containsAll(listOf("approval", "receipt", "answer")))
            }
            val collapse = context.getString(R.string.chat_process_collapse_desc, 3)
            val expand = context.getString(R.string.chat_process_expand_desc, 3)
            assertMainRows(expanded = false)
            compose.onNodeWithContentDescription(expand).performClick()
            assertMainRows(expanded = true)
            compose.onNodeWithContentDescription(collapse).performClick()
            assertMainRows(expanded = false)

            compose.runOnIdle {
                jumpId = "first"
                jumpNonce++
            }
            val beforeFold = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()) }
            assertFalse(beforeFold.following)

            // Search and outline pass the original message id to the mounted stream.
            compose.runOnIdle {
                continuity.showChatSearchBar.value = true
                continuity.chatSearchQuery.value = second
                continuity.chatSearchMatchId.value = "second"
                jumpId = "second"
                jumpNonce++
            }
            compose.onNodeWithText(answer, substring = true, useUnmergedTree = true).assertIsDisplayed()
            if (paper) {
                val processButton = context.getString(R.string.chat_paper_process_chevron)
                compose.onNode(hasText(processButton) and hasTestTag("stream-process-$sessionId:answer")).performClick()
                compose.runOnIdle { assertEquals("answer", continuity.processTurn.value) }
                compose.onNodeWithText(first, substring = true, useUnmergedTree = true).assertIsDisplayed()
                compose.onNodeWithText(followUp, substring = true, useUnmergedTree = true).assertIsDisplayed()
                compose.onNodeWithText(second, substring = true, useUnmergedTree = true).assertIsDisplayed()
                compose.runOnIdle { remoteTrace = TurnProcessDetail("Server trace arrived.") }
                compose.onNodeWithText("Server trace arrived.").assertIsDisplayed()
                compose.onNodeWithText(first, substring = true, useUnmergedTree = true).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.common_close_panel)).performClick()
                assertTrue(hits.toString(), hits.isEmpty())
            }
        } finally {
            GlassProbe.testTrace = trace
        }
    }

    private fun exercise(paper: Boolean, withPolicy: Boolean = false) {
        val continuity = ChatContinuity()
        var data by mutableStateOf(history("Recording the first observation."))
        val original = data.turns.last().fullText
        val hits = CopyOnWriteArrayList<String>()
        val skin = if (paper) "paper" else "glass"
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true
                ) {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize().background(if (paper) JournalPaper.page(false) else Color(0xFFE7F3EE)).safeDrawingPadding()) {
                            if (paper) JournalMessageStream(
                                onOpenOutline = {}, continuity = continuity, mapData = data, resources = streamResources,
                                agent = "Cove Lab", chatActive = true, nightMode = false, palette = "mint",
                                hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                                justSentNonce = 0L, chatOpenNonce = 1L, chatLoadedNonce = 1L,
                                jumpTargetMessageId = null, jumpNonce = 0L,
                                pureReadingMode = false, streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                                topContentPadding = 10.dp, bottomContentPadding = 10.dp,
                                onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) },
                                onTurnTap = {}, onReEditTurn = {}, onQuoteTurn = {}, onViewProcess = {},
                                onImageTap = {}, onEdgeLevels = {}
                            ) else VerticalMarkdownStream(
                                onOpenOutline = {}, continuity = continuity, mapData = data, resources = streamResources,
                                agent = "Cove Lab", chatActive = true, nightMode = false, palette = "mint",
                                hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                                justSentNonce = 0L, chatOpenNonce = 1L, chatLoadedNonce = 1L,
                                jumpTargetMessageId = null, jumpNonce = 0L,
                                pureReadingMode = false, streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                                topContentPadding = 10.dp, bottomContentPadding = 10.dp,
                                onLoadOlder = {}, onLoadAnchor = { _, done -> done(false) },
                                onTurnTap = {}, onReEditTurn = {}, onQuoteTurn = {}, onViewProcess = {},
                                onImageTap = {}
                            )
                        }
                    }
                }
            }
            assertTrue(compose.onAllNodesWithText("Cove Lab", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
            val status = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.status_running)
            compose.onNodeWithText(status, substring = true, useUnmergedTree = true).assertExists()
            val list = compose.onNode(hasScrollAction())
            compose.onNodeWithText(original, substring = true, useUnmergedTree = true).assertExists()
            if (withPolicy) {
                compose.waitForIdle()
                saveViewport("policy-$skin-native")
            }
            list.performTouchInput { swipeDown(durationMillis = 500) }
            compose.waitForIdle()
            val anchor = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()) }
            assertFalse("A manual drag must release follow mode", anchor.following)
            if (!withPolicy) saveViewport("stream-$skin")
            compose.runOnIdle { data = history(original + " The tide gauge now reads 1.2 metres.") }
            compose.waitForIdle()
            val after = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()) }
            assertEquals(anchor.messageId, after.messageId)
            assertEquals(anchor.messageOffset, after.messageOffset)
            assertFalse(after.following)
            if (paper) assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    private fun history(lastText: String): PocketModels.ConversationMapData {
        val records = (0 until 36).map { i ->
            val user = i % 2 == 0
            JSONObject().put("id", "field-$i").put("role", if (user) "user" else "assistant")
                .put("createdAt", "2026-12-01T09:15:00Z")
                .put("status", if (i == 35) "streaming" else "final")
                .put("text", when {
                    i == 35 -> lastText
                    user -> "Where was sample ${i / 2 + 1} collected?"
                    else -> "Sample ${i / 2 + 1} came from the south side of the cove, just below the waterline."
                })
        }
        return PocketModels.buildMapFromMessages("fixture:stream-reading", records)
    }

    private fun saveViewport(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        try {
            instrumentation.targetContext.openFileOutput("$name.png", 0).use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }
}

internal val streamResources = object : ChatResources {
    override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
    override fun camera() = ""
    override fun saveCamera(value: String) = Unit
    override fun thumbnail(url: String): android.graphics.Bitmap? = null
    override fun attachment(url: String): File = error("No attachments in the reading fixture")
    override fun children(): List<PocketModels.SessionItem> = emptyList()
    override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No child sessions")
}
