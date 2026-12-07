package com.lumi.agentpocket

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class TurnProcessChildReaderInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassReadsFoldedPlatformThoughtsAndReturnsFromWorkspaceMarkdown() = exercise(paper = false)
    @Test fun paperReadsFoldedPlatformThoughtsAndReturnsFromWorkspaceMarkdown() = exercise(paper = true)

    private fun exercise(paper: Boolean) {
        val sessionId = "fixture:survey-process"
        val sourceUrl = "docs/DESIGN_NOTES.md"
        val linkLabel = "Open station notes"
        val fieldObservation = "The red buoy is visible."
        val semanticOnly = "The western marker is submerged."
        val adapter = object : PlatformRenderer by GenericFallbackRenderer {
            override val phaseAliases =
                mapOf("surveying" to StreamMessagePhase.Commentary, "reported" to StreamMessagePhase.FinalAnswer)

            override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) =
                MessagePlatformPresentation(thoughts = node.meta?.optString("fieldObservation").orEmpty())
        }
        val registry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(renderer = adapter)))
        fun message(id: String, role: String, text: String, phase: String, observation: String = "") =
            JSONObject().put("id", id).put("role", role).put("text", text).put("status", "final")
                .put("createdAt", "2026-12-04T00:00:00Z")
                .put("meta", JSONObject().put("phase", phase).put("fieldObservation", observation))
        val map = PocketModels.buildMapFromMessages(sessionId, listOf(
            message("question", "user", "Compare the survey stations.", ""),
            message("log", "assistant", "[$linkLabel]($sourceUrl)", "surveying", fieldObservation).apply {
                put("documentRefs", JSONArray().put(JSONObject().put("refIndex", 17)
                    .put("label", sourceUrl).put("ext", "md").put("rev", "survey-child-17")))
            },
            message("thought-only", "assistant", "", "surveying", semanticOnly),
            message("answer", "assistant", "The survey is complete.", "reported")
        ))
        val projection = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = sessionId
                agent = "survey"
                displayTitle = "Survey"
                status = "idle"
            },
            mapData = map,
            chatStatus = "idle"
        ).chatProjection()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val library = AndroidPocketPackLibrary(context)
        val base = library.builtins().single { it.identity.baseSkin == if (paper) "paper_journal" else "liquid_glass" }
        val pack = library.inspect(PocketStudioDraft.copyOf(base, "Survey").copy(
            streamPolicy = StreamPolicy(process = StreamPolicy.Process.DETAIL)
        ).archive())
        val continuity = ChatContinuity()
        val dispatch: PocketDispatch = { intent ->
            when (intent) {
                is PocketIntent.OpenProcess -> continuity.processTurn.value = intent.id
                PocketIntent.CloseProcess -> continuity.processTurn.value = null
                else -> Unit
            }
            true
        }
        val hits = CopyOnWriteArrayList<String>()
        val previousTrace = GlassProbe.testTrace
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
                            NativeChatScreen(projection, streamResources, continuity, dispatch, paper)
                            continuity.processTurn.value?.let { id ->
                                val state = TurnProcessProjection(
                                    sessionId, TurnProcessDetail(""), false, "mint", id,
                                    processEntries = rememberStreamProcessEntries(continuity, id),
                                    resources = streamResources, renderer = adapter
                                )
                                val close = { continuity.processTurn.value = null }
                                ProvideTurnProcessReading(sessionId, id) {
                                    if (paper) PaperTurnProcessPage(state, onClose = close)
                                    else TurnProcessPage(state, onClose = close)
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithText(linkLabel, substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(fieldObservation, substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("stream-process-$sessionId:answer").performClick()
            compose.onNodeWithText(fieldObservation, substring = true, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(semanticOnly, substring = true, useUnmergedTree = true).assertIsDisplayed()
            val page = compose.onNodeWithText(linkLabel, substring = true, useUnmergedTree = true).assertIsDisplayed()
            val originalTop = page.fetchSemanticsNode().boundsInRoot.top
            val layouts = mutableListOf<TextLayoutResult>()
            page.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val offset = layout.layoutInput.text.text.indexOf(linkLabel)
            assertTrue(offset >= 0)
            page.performTouchInput { click(layout.getBoundingBox(offset + 2).center) }
            compose.onNodeWithText("DESIGN_NOTES.md", useUnmergedTree = true).assertIsDisplayed()
            val body = hasText("Dual-Skin Reader Architecture", substring = true) or
                hasText("双皮肤原生阅览架构", substring = true)
            compose.waitUntil(8_000) { compose.onAllNodes(body, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(body, useUnmergedTree = true).assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("DESIGN_NOTES.md", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { assertEquals("answer", continuity.processTurn.value) }
            compose.onNodeWithText(linkLabel, substring = true, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(semanticOnly, substring = true, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(originalTop, page.fetchSemanticsNode().boundsInRoot.top, 1f)
            if (paper) assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = previousTrace
        }
    }
}
