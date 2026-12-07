package com.lumi.agentpocket

import androidx.compose.runtime.*
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

class StreamPlatformIntegrationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperReadsANewPlatformsTurnPhases() = exercise(true)
    @Test fun glassReadsANewPlatformsTurnPhases() = exercise(false)

    @Test fun newPlatformLayoutsInDaylightAndNightGlass() = exercise(false, captureForms = true)
    @Test fun newPlatformLayoutsInDaylightAndNightPaper() = exercise(true, captureForms = true)

    private fun exercise(paper: Boolean, captureForms: Boolean = false) {
        val (registry, state) = productionSurveyFixture()
        val map = requireNotNull(state.mapData)
        val sid = requireNotNull(state.activeSession).id
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val library = AndroidPocketPackLibrary(instrumentation.targetContext)
        val base = library.builtins().single { it.identity.baseSkin == if (paper) "paper_journal" else "liquid_glass" }
        var pack by mutableStateOf(base)
        var night by mutableStateOf(false)
        val continuity = ChatContinuity()
        compose.setContent {
            CompositionLocalProvider(
                LocalChatPlatformRegistry provides registry,
                LocalPocketPack provides pack, LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                LocalPaperJournal provides paper, LocalReduceMotion provides true
            ) {
                val projection = remember(night) { state.copy(nightMode = night).chatProjection() }
                AgentPocketTheme(night) { NativeChatScreen(projection, streamResources, continuity, { true }, paper) }
            }
        }
        compose.onNodeWithText("What is the next bearing?", substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Survey in progress.", substring = true, useUnmergedTree = true).assertDoesNotExist()
        val pending = instrumentation.targetContext.getString(R.string.platform_badge_approval_pending)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(pending))
        compose.onNodeWithText(pending, useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Due north.", substring = true))
        if (captureForms) {
            val skin = if (paper) "paper" else "glass"
            val trace = CopyOnWriteArrayList<String>()
            val previous = GlassProbe.testTrace
            GlassProbe.testTrace = GlassTrace { trace.add(it) }
            try {
                for (dark in listOf(false, true)) {
                    for (form in listOf(StreamPolicy.Form.BUBBLES, StreamPolicy.Form.JOURNAL,
                        StreamPolicy.Form.TERMINAL, StreamPolicy.Form.READER)) {
                        val candidate = library.inspect(PocketStudioDraft.copyOf(base, "Survey").copy(
                            streamPolicy = StreamPolicy(form = form)
                        ).archive())
                        compose.runOnIdle { pack = candidate; night = dark }
                        compose.onNodeWithText("Due north.", substring = true, useUnmergedTree = true).assertIsDisplayed()
                        val mode = if (dark) "night" else "day"
                        compose.mainClock.advanceTimeBy(400)
                        compose.waitForIdle()
                        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
                        try {
                            instrumentation.targetContext.openFileOutput("survey-$skin-$mode-${form.name.lowercase()}.png", 0).use {
                                check(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally { bmp.recycle() }
                    }
                }
                if (paper) org.junit.Assert.assertTrue(trace.toString(), trace.isEmpty())
            } finally { GlassProbe.testTrace = previous }
        }
        compose.runOnIdle { continuity.turnInspectorSelection.value = TurnInspectorSelection.from(sid, map.turns.single { it.id == "a1" }) }
        compose.onNodeWithText("Light visible from the ridge", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }
}

internal fun productionSurveyFixture(withSecondProcessUpdate: Boolean = false): Pair<ChatPlatformRegistry, AgentPocketUiState> {
    val sid = "survey:fixture"
    val adapter = object : PlatformRenderer by GenericFallbackRenderer {
        override val phaseAliases = mapOf("surveying" to StreamMessagePhase.Commentary, "reported" to StreamMessagePhase.FinalAnswer)
        override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean) =
            MessagePlatformPresentation(thoughts = node.meta?.optString("fieldObservation").orEmpty())
    }
    val registry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(renderer = adapter)))
    fun message(id: String, role: String, text: String, phase: String = "") =
        JSONObject().put("id", id).put("role", role).put("text", text).put("status", "final")
            .put("createdAt", "2026-12-04T00:00:00Z").put("meta", JSONObject().put("phase", phase))
    val firstAnswer = message("a1", "assistant", "West pier confirmed.", "reported")
    firstAnswer.getJSONObject("meta").put("fieldObservation", "Light visible from the ridge")
    val map = PocketModels.buildMapFromMessages(sid, buildList {
        add(message("q1", "user", "Where is the first station?"))
        add(message("log", "assistant", "Survey in progress.", "surveying"))
        if (withSecondProcessUpdate) add(message("log-2", "assistant", "Checking the western marker.", "surveying"))
        add(message("notice", "assistant", "", "surveying").apply {
            getJSONObject("meta").put("approval", "pending").put("fieldObservation", "Awaiting field access")
        })
        add(firstAnswer)
        add(message("q2", "user", "What is the next bearing?"))
        add(message("a2", "assistant", "Due north.", "reported"))
    })
    return registry to AgentPocketUiState(
        activeSession = PocketModels.SessionItem().apply { id = sid; agent = "survey"; displayTitle = "Survey"; status = "idle" },
        mapData = map, chatStatus = "idle"
    )
}
