package com.lumi.agentpocket

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class NativePlatformTurnActionInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperChatRoutesNativeActions() = verify(paper = true)
    @Test fun glassChatRoutesNativeActions() = verify(paper = false)

    private fun verify(paper: Boolean) {
        val original = state()
        val live = mutableStateOf(original)
        val calls = mutableListOf<RemoteTurnRequest>()
        val platform = object : RemoteTurnPolicy {
            override fun target(node: PocketModels.TurnNode): NativeTarget? = node.meta?.optJSONObject("surveyCommand")?.let {
                val verbs = it.getJSONObject("verbs")
                NativeTarget(node.id, it.getString("record"), it.getLong("revision"),
                    wireActions.filterKeys(verbs::has).values.toSet(), wireActions.filterKeys { key -> verbs.optBoolean(key) }.values.toSet())
            }

            override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean =
                target is NativeTarget && history.turns.singleOrNull { it.id == target.id }?.let(::target) == target

            override fun submit(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) {
                calls.add(request)
                finished(RemoteTurnReceipt(RemoteTurnStatus.COMPLETED))
            }
        }
        val registry = ChatPlatformRegistry(mapOf("survey" to ChatPlatformPolicy(remoteTurns = platform)))
        val continuity = ChatContinuity()
        compose.setContent {
            val input = live.value
            val projection = remember(input) { input.chatProjection() }
            CompositionLocalProvider(
                LocalChatPlatformRegistry provides registry,
                LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                LocalPaperJournal provides paper,
                LocalReduceMotion provides true
            ) {
                AgentPocketTheme(false) { NativeChatScreen(projection, resources, continuity, { true }, paper) }
            }
        }

        fun openDetails() {
            compose.onNodeWithText(MESSAGE, useUnmergedTree = true).performTouchInput { click() }
            compose.waitUntilAtLeastOneExists(hasText(label(RemoteTurnAction.RERUN.label)))
        }

        compose.runOnIdle { live.value = state(online = false) }
        openDetails()
        button(RemoteTurnAction.RERUN.label).assertIsNotEnabled().performTouchInput { click() }
        button(R.string.remote_turn_offline).assertIsDisplayed()
        compose.runOnIdle { assertTrue(calls.isEmpty()) }
        compose.runOnIdle { live.value = original }
        button(RemoteTurnAction.RERUN.label).assertIsEnabled().performClick()
        button(R.string.remote_turn_completed).assertIsDisplayed()
        button(R.string.remote_turn_close).performClick()

        openDetails()
        button(RemoteTurnAction.DELETE.label).performClick()
        compose.runOnIdle { live.value = state(canAlter = false) }
        val delete = compose.onNode(hasText(label(R.string.chat_confirm_delete)) and hasClickAction())
        delete.assertIsNotEnabled().performTouchInput { click() }
        button(R.string.remote_turn_withdrawn).assertIsDisplayed()
        compose.runOnIdle { live.value = original }
        delete.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, calls.size) }
        button(R.string.remote_turn_reselect).performClick()
        button(RemoteTurnAction.DELETE.label).performClick()
        delete.assertIsEnabled().performClick()
        button(R.string.remote_turn_completed).assertIsDisplayed()
        button(R.string.remote_turn_close).performClick()

        openDetails()
        button(RemoteTurnAction.EDIT.label).performClick()
        compose.onNode(hasSetTextAction() and hasText(MESSAGE)).performTextReplacement("Updated field report")
        button(R.string.remote_turn_save).assertIsEnabled().performClick()
        button(R.string.remote_turn_completed).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(RemoteTurnAction.RERUN, RemoteTurnAction.DELETE, RemoteTurnAction.EDIT), calls.map { it.action })
            assertEquals(listOf(null, null, "Updated field report"), calls.map { it.text })
            assertTrue(calls.all { it.sessionId == SESSION_ID && (it.target as NativeTarget).nativeRecord == "survey-record/beam-4" })
            assertEquals(3, calls.map { it.operationId }.toSet().size)
        }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun button(id: Int) = compose.onNodeWithText(label(id))

    private data class NativeTarget(
        val id: String,
        val nativeRecord: String,
        val revision: Long,
        override val supported: Set<RemoteTurnAction>,
        override val authorized: Set<RemoteTurnAction>
    ) : RemoteTurnTarget

    private fun state(canAlter: Boolean = true, online: Boolean = true): AgentPocketUiState {
        val row = JSONObject().put("id", "field-row").put("role", "assistant").put("status", "final").put("text", MESSAGE)
            .put("createdAt", "2026-12-04T00:00:00Z")
            .put("meta", JSONObject().put("surveyCommand", JSONObject()
                .put("record", "survey-record/beam-4").put("revision", 11L)
                .put("verbs", JSONObject().put("rescan", true).put("revise", canAlter).put("remove", canAlter))))
        return AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = SESSION_ID
                agent = "survey"
                displayTitle = "Field survey"
                status = "idle"
                writable = true
            },
            connMeta = PocketModels.ConnectionMeta().apply { this.online = online },
            mapData = PocketModels.buildMapFromMessages(SESSION_ID, listOf(row))
        )
    }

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
        const val SESSION_ID = "survey:turn-actions-fixture"
        const val MESSAGE = "Beam four is ready for inspection."
        val wireActions = mapOf("rescan" to RemoteTurnAction.RERUN, "revise" to RemoteTurnAction.EDIT, "remove" to RemoteTurnAction.DELETE)
    }
}
