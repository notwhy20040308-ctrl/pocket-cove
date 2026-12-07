package com.lumi.agentpocket

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComposerEditInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperComposerKeepsNewerDraftWhenPermissionIsWithdrawnDuringPreflight() =
        verify(paper = true, revoke = true)

    @Test fun glassComposerAppendsTheExplicitSameTurnInputThroughTheRealSender() =
        verify(paper = false, revoke = false)

    @Test fun glassComposerChecksTheOriginalNumberAfterLeavingWithABodyAlreadySent() =
        verify(paper = false, revoke = false, loseReply = true)

    private fun verify(paper: Boolean, revoke: Boolean, loseReply: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = UUID.randomUUID().toString()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val atPreflight = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val pocket = PocketStore(context, host)
        val jobs = scope.coroutineContext.job
        jobs.invokeOnCompletion {
            pocket.close()
            context.deleteDatabase(PairedHostRegistry.database(host))
        }
        try {
            GuardedTurnActionInteractionTest.Gateway(
                host, holdReply = loseReply, composerSessionId = SESSION, multipleInputs = !paper,
                beforeActionRead = { reads ->
                    if (revoke && reads == 2) {
                        atPreflight.countDown()
                        check(releaseRead.await(20, TimeUnit.SECONDS))
                    }
                }
            ).use { gateway ->
                pocket.put("net_mode", "lan")
                pocket.put("app_key", "composer-edit-loopback")
                pocket.put("lan_base", gateway.url)
                PocketHttp.candidateEndpoints(pocket).forEach { PocketHttp.rememberGatewayId(pocket, it, host) }
                val row = JSONObject("""{"id":"input-a","role":"user","text":"Original","status":"final"}""")
                if (!paper) row.put("turnId", "ship-head")
                val map = PocketModels.buildMapFromMessages(SESSION, listOf(row))
                val state = MutableStateFlow(AgentPocketUiState(
                    activeSession = session(), chatStatus = "idle", chatOpenNonce = 1L,
                    connMeta = PocketModels.ConnectionMeta().apply { online = true },
                    mapData = map, activeDraft = WorkbenchModels.SessionDraft(SESSION, "Composer edit", revision = 7)
                ))
                val directory = WorkbenchDirectoryController(context, pocket, scope, state, {}, {}, {}, {}, {})
                val updates = AppUpdateController(context, pocket, scope, state, {})
                val aux = SessionAuxController(context, pocket, scope, state, {})
                val history = SessionHistoryController(context, pocket, scope, state, directory, updates, aux, {},
                    { WorkbenchModels.SessionDraft(it) }, { _, _ -> })
                val sender = SessionSendController(context, pocket, scope, state, history, directory, {}, {})
                val edit = ChatEditBannerCoordinator.startReEdit(SESSION, map.turns.single(), canInPlaceEdit = true)
                    as ChatReEditTransition.EnterBanner
                val continuity = ChatContinuity().apply {
                    composerBanner.value = ChatEditBannerCoordinator.toComposerBanner(edit.banner)
                }
                compose.setContent {
                    val live by state.collectAsState()
                    val projection = live.chatProjection()
                    CompositionLocalProvider(
                        LocalPaperJournal provides paper,
                        LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                        LocalReduceMotion provides true
                    ) {
                        AgentPocketTheme(false) {
                            NativeChatScreen(projection, resources, continuity, { intent ->
                                when (intent) {
                                    is PocketIntent.EditTurnAndResend -> sender.editTurnAndResend(intent.messageId, intent.text)
                                    is PocketIntent.UpdateDraft -> { sender.updateActiveDraft(intent.text); true }
                                    else -> true
                                }
                            }, paper)
                        }
                    }
                }
                val editSend = context.getString(R.string.chat_composer_replay_inplace_desc)
                val appendLabel = context.getString(R.string.chat_banner_inplace_edit_prefix, "").substringBefore(" ·")
                compose.onNodeWithText(appendLabel, substring = true).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.chat_banner_switch_to_new)).performClick()
                compose.onNodeWithText(context.getString(R.string.chat_banner_switch_to_inplace)).performClick()
                compose.onNodeWithText(appendLabel, substring = true).assertIsDisplayed()
                val sample = if (paper) "paper" else "glass"
                val labels = JSONObject()
                for ((locale, verb) in listOf(Locale.ENGLISH to "Append", Locale.SIMPLIFIED_CHINESE to "追加")) {
                    val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
                    val description = localized.getString(R.string.chat_composer_replay_inplace_desc)
                    assertTrue(description.contains(verb, ignoreCase = true))
                    labels.put(locale.toLanguageTag(), JSONObject()
                        .put("banner", localized.getString(R.string.chat_banner_inplace_edit_prefix, "12:00"))
                        .put("select", localized.getString(R.string.chat_banner_switch_to_inplace))
                        .put("send", description))
                }
                context.openFileOutput("composer-append-$sample.json", 0).bufferedWriter().use { it.write(labels.toString(2)) }
                val image = compose.onRoot().captureToImage().asAndroidBitmap()
                try {
                    context.openFileOutput("composer-append-$sample.png", 0).use { out ->
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                    }
                } finally { image.recycle() }
                try {
                    compose.onNodeWithContentDescription(editSend).assertIsEnabled().performClick()
                    if (revoke) {
                        assertTrue(atPreflight.await(12, TimeUnit.SECONDS))
                        compose.runOnIdle {
                            assertTrue(state.value.activeDraft.text.isEmpty())
                            sender.updateActiveDraft("Newer draft")
                            state.update { it.copy(activeSession = session(writable = false)) }
                        }
                        compose.runOnIdle { state.update { it.copy(activeSession = session()) } }
                    }
                    if (loseReply) {
                        assertTrue(gateway.bodyReceived.await(12, TimeUnit.SECONDS))
                        compose.runOnIdle { state.update { it.copy(activeSession = null) } }
                        compose.runOnIdle { state.update { it.copy(activeSession = session(), chatOpenNonce = 2L) } }
                    }
                } finally {
                    releaseRead.countDown()
                    gateway.releaseReply.countDown()
                }
                compose.waitUntil(timeoutMillis = 15_000) {
                    state.value.sendingOperations.isEmpty() && (revoke || gateway.posts.isNotEmpty())
                }
                if (revoke) {
                    assertEquals("Newer draft", state.value.activeDraft.text)
                    assertTrue(gateway.posts.isEmpty())
                    assertEquals(listOf("/turn-actions?messageId=input-a", "/turn-actions?messageId=input-a"),
                        gateway.actionReads.toList())
                } else {
                    if (loseReply) {
                        val id = gateway.posts.single().getString("operationId")
                        compose.waitUntil(timeoutMillis = 15_000) {
                            gateway.receiptReads.contains("/operations/$id") && state.value.activeDraft.text.isEmpty()
                        }
                        assertEquals(listOf("/operations/$id"), gateway.receiptReads.toList())
                    }
                    assertTrue(state.value.activeDraft.text.isEmpty())
                    val sent = gateway.posts.single()
                    assertEquals("ship-head", sent.getString("turnId"))
                    assertEquals("input-a", sent.getString("messageId"))
                    assertEquals("Composer edit", sent.getString("text"))
                    assertFalse(sent.getBoolean("revert"))
                    assertFalse(sent.has("confirmFileRevert"))
                    assertEquals(listOf("/turn-actions?turnId=ship-head", "/turn-actions?turnId=ship-head&messageId=input-a",
                        "/turn-actions?turnId=ship-head&messageId=input-a"), gateway.actionReads.toList())
                }
            }
        } finally {
            releaseRead.countDown()
            jobs.cancel()
        }
    }

    private fun session(writable: Boolean = true) = PocketModels.SessionItem().apply {
        id = SESSION
        agent = "codex"
        status = "idle"
        this.writable = writable
        capabilities.addAll(listOf("send", "turnActions", "editAndResend"))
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
        const val SESSION = "codex:composer-edit-wire"
    }
}
