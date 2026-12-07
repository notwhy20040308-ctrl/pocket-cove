package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class StreamSemanticFreezeInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassMergesOlderSemanticsAndHoldsTailUntilFollow() = exercise(paper = false)
    @Test fun paperMergesOlderSemanticsAndHoldsTailUntilFollow() = exercise(paper = true)

    private fun exercise(paper: Boolean) {
        val sessionId = "survey:viewport"
        val adapter = object : PlatformRenderer by GenericFallbackRenderer {
            override val phaseAliases =
                mapOf("surveying" to StreamMessagePhase.Commentary, "reported" to StreamMessagePhase.FinalAnswer)

            override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation {
                val phase = node.meta?.optString("phase").orEmpty()
                val prefix = when (node.id) {
                    "older" -> "Older"
                    "tail" -> "Tail"
                    else -> ""
                }
                return MessagePlatformPresentation(
                    thoughts = node.meta?.optString("fieldObservation").orEmpty(),
                    badges = if (prefix.isEmpty()) emptyList()
                    else listOf(MessageMetaBadge("$prefix stage: $phase")),
                )
            }
        }
        val registry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(renderer = adapter)))
        val initialOlder = "The older station was dry."
        val updatedOlder = "The older station is submerged."
        val initialTail = "The tail station was open."
        val updatedTail = "The tail station is closed."
        fun row(id: String, role: String, body: String, phase: String = "", observation: String = "") =
            JSONObject().put("id", id).put("role", role).put("status", "final").put("text", body)
                .put("createdAt", "2026-12-04T08:00:00Z")
                .put("meta", JSONObject().put("phase", phase).put("fieldObservation", observation))
        fun history(
            olderPhase: String = "surveying",
            olderObservation: String = initialOlder,
            tailPhase: String = "surveying",
            tailObservation: String = initialTail,
        ): PocketModels.ConversationMapData {
            val archive = (1..10).flatMap { number ->
                listOf(
                    row("archived-question-$number", "user", "Can you read marker $number?"),
                    row("archived-answer-$number", "assistant", "Archived station observation $number.", "reported")
                )
            }
            return PocketModels.buildMapFromMessages(sessionId, archive + listOf(
                row("q1", "user", "Where is the older station?"),
                row("older", "assistant", "Older station report.", olderPhase, olderObservation),
                row("first-reply", "assistant", "Initial reply.", "reported"),
                row("anchor", "user", "Where is the reading position?"),
                row("anchor-reply", "assistant", "A fixed answer for the reading position.", "reported"),
                row("q2", "user", "Where is the current station?"),
                row("tail", "assistant", "Current station report.", tailPhase, tailObservation),
            ))
        }
        var data by mutableStateOf(history())
        val session = PocketModels.SessionItem().apply {
            id = sessionId
            agent = "survey"
            displayTitle = "Survey"
            status = "idle"
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = AndroidPocketPackLibrary(context)
        val base = library.builtins().single { it.identity.baseSkin == if (paper) "paper_journal" else "liquid_glass" }
        val pack = library.inspect(PocketStudioDraft.copyOf(base, "Frozen survey").copy(
            streamPolicy = StreamPolicy(process = StreamPolicy.Process.INLINE)
        ).archive())
        val continuity = ChatContinuity().apply {
            reading = ReadingAnchor("anchor", data.turns.asReversed().map { it.id }, null, 0, 0, false)
        }
        val hits = CopyOnWriteArrayList<String>()
        val trace = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalChatPlatformRegistry provides registry,
                    LocalPocketPack provides pack,
                    LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true,
                ) {
                    AgentPocketTheme(false) {
                        Box(Modifier.fillMaxSize()) {
                            val projection = remember(data) {
                                AgentPocketUiState(activeSession = session, mapData = data, chatStatus = "idle").chatProjection()
                            }
                            NativeChatScreen(projection, streamResources, continuity, { true }, paper)
                        }
                    }
                }
            }
            val unread = context.getString(R.string.chat_jump_latest_unread)
            fun text(value: String) = compose.onNodeWithText(value, substring = true, useUnmergedTree = true)
            fun reading() = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()) }
            fun assertSameReading(anchor: ReadingAnchor) {
                val current = reading()
                assertFalse(current.following)
                assertEquals(anchor.messageId, current.messageId)
                assertEquals(anchor.messageOffset, current.messageOffset)
            }
            fun noHiddenUpdates() = compose.onNodeWithContentDescription(unread).assertDoesNotExist()
            fun readLatest() {
                compose.onNodeWithContentDescription(unread).performClick()
                assertTrue(reading().following)
                noHiddenUpdates()
            }

            val stream = compose.onNode(hasScrollToIndexAction())
            stream.performScrollToNode(hasText(initialOlder, substring = true))
            text(initialOlder).assertIsDisplayed()
            val anchor = reading()
            assertFalse(anchor.following)
            assertTrue("Expected an older reading anchor: $anchor", anchor.messageId in anchor.order && anchor.messageId != "tail")
            noHiddenUpdates()
            compose.runOnIdle { data = history(olderPhase = "reported") }
            text("Older stage: reported").assertIsDisplayed()
            noHiddenUpdates()
            assertSameReading(anchor)
            compose.runOnIdle { data = history(olderPhase = "reported", olderObservation = updatedOlder) }
            text(updatedOlder).assertIsDisplayed()
            text(initialOlder).assertDoesNotExist()
            noHiddenUpdates()
            assertSameReading(anchor)

            compose.runOnIdle { data = history("reported", updatedOlder, tailPhase = "reported") }
            compose.onNodeWithContentDescription(unread).assertIsDisplayed()
            assertSameReading(anchor)
            readLatest()
            text("Tail stage: reported").assertIsDisplayed()
            text(initialTail).assertIsDisplayed()

            for (attempt in 1..3) {
                stream.performTouchInput {
                    // The full chat overlays a top bar and a composer on the list edges.
                    swipe(percentOffset(0.45f, 0.38f), percentOffset(0.45f, 0.75f), durationMillis = 400)
                }
                compose.waitForIdle()
                if (!reading().following) break
            }
            val afterDrag = reading()
            assertFalse("Dragging into the archived questions should stop following: $afterDrag", afterDrag.following)
            noHiddenUpdates()
            compose.runOnIdle { data = history("reported", updatedOlder, "reported", updatedTail) }
            compose.onNodeWithContentDescription(unread).assertIsDisplayed()
            assertSameReading(afterDrag)
            readLatest()
            text(updatedTail).assertIsDisplayed()
            text(initialTail).assertDoesNotExist()
            if (paper) assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = trace
        }
    }
}
