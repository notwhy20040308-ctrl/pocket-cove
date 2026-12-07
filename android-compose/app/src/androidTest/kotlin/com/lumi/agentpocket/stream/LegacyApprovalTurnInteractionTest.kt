package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class LegacyApprovalTurnInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassKeepsBothQuestionsInDefaultAndDetail() = exercise(paper = false)
    @Test fun paperKeepsBothQuestionsInDefaultAndDetail() = exercise(paper = true)

    private fun exercise(paper: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = AndroidPocketPackLibrary(context)
        val base = library.builtins().single { it.identity.baseSkin == if (paper) "paper_journal" else "liquid_glass" }
        val detail = library.inspect(PocketStudioDraft.copyOf(base, "Legacy approvals").copy(
            streamPolicy = StreamPolicy(process = StreamPolicy.Process.DETAIL)
        ).archive())
        val sessionId = "fixture:approvals"
        val first = "Where did the first survey begin?"
        val second = "Where did the second survey begin?"
        val firstReply = "It started at the north pier."
        val secondReply = "It started at the west pier."
        val process = "Checking the first station marker."
        fun row(id: String, role: String, body: String, phase: String? = null, approval: String? = null) =
            JSONObject().put("id", id).put("role", role).put("text", body).put("status", "final")
                .put("createdAt", "2026-12-04T08:00:00Z").put("meta", JSONObject().apply {
                    phase?.let { put("phase", it) }
                    approval?.let { put("approval", it) }
                })
        val map = PocketModels.buildMapFromMessages(sessionId, listOf(
            row("u1", "user", first),
            row("p1", "assistant", process, phase = "commentary"),
            row("a1", "assistant", firstReply, approval = "approved"),
            row("u2", "user", second),
            row("a2", "assistant", secondReply, phase = "final_answer")
        ))
        val projection = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = sessionId
                agent = "codex"
                displayTitle = "Survey"
                status = "idle"
            },
            mapData = map,
            chatStatus = "idle"
        ).chatProjection()
        val continuity = ChatContinuity()
        var pack by mutableStateOf(base)
        val dispatch: PocketDispatch = { intent ->
            when (intent) {
                is PocketIntent.SessionMenu -> continuity.showHeaderMenu.value = intent.open
                is PocketIntent.OpenProcess -> continuity.processTurn.value = intent.id
                PocketIntent.CloseProcess -> continuity.processTurn.value = null
                else -> Unit
            }
            true
        }
        val hits = CopyOnWriteArrayList<String>()
        val savedTrace = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalPocketPack provides pack,
                    LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true
                ) {
                    AgentPocketTheme(false) {
                        Box(Modifier.fillMaxSize()) {
                            NativeChatScreen(projection, streamResources, continuity, dispatch, paper)
                            continuity.processTurn.value?.let { reply ->
                                val state = TurnProcessProjection(
                                    sessionId, TurnProcessDetail(""), false, "mint", reply,
                                    processEntries = rememberStreamProcessEntries(continuity, reply),
                                    resources = streamResources, renderer = CodexPlatformRenderer
                                )
                                val close = { continuity.processTurn.value = null }
                                ProvideTurnProcessReading(sessionId, reply) {
                                    if (paper) PaperTurnProcessPage(state, onClose = close)
                                    else TurnProcessPage(state, onClose = close)
                                }
                            }
                        }
                    }
                }
            }

            for (candidate in listOf(base, detail)) {
                compose.runOnIdle { pack = candidate }
                val order = compose.runOnIdle { requireNotNull(continuity.captureReading?.invoke()).order }
                assertEquals(listOf("a2", "u2", "a1", "u1"), order)
                compose.onNodeWithText(second, substring = true, useUnmergedTree = true).assertIsDisplayed()
                compose.onNodeWithText(process, substring = true, useUnmergedTree = true).assertDoesNotExist()
                compose.onNodeWithContentDescription(context.getString(R.string.chat_topbar_more_actions)).performClick()
                compose.onNodeWithText(context.getString(R.string.chat_menu_quick_outline)).performClick()
                compose.onNodeWithText(context.getString(R.string.chat_outline_turn_count, 2)).assertIsDisplayed()
                compose.onNode(hasClickAction() and hasText("#1") and hasText(first)).assertIsDisplayed()
                compose.onNode(hasClickAction() and hasText("#2") and hasText(second)).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.chat_outline_close)).performClick()
            }

            compose.onNodeWithTag("stream-process-$sessionId:a1").performClick()
            compose.runOnIdle { assertEquals("a1", continuity.processTurn.value) }
            compose.onNodeWithText(process, substring = true, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.common_close_panel)).performClick()
            compose.runOnIdle { assertEquals(null, continuity.processTurn.value) }
            if (paper) assertTrue(hits.toString(), hits.isEmpty())
        } finally {
            GlassProbe.testTrace = savedTrace
        }
    }
}
