package com.lumi.agentpocket

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

@OptIn(ExperimentalTestApi::class)
class TurnActionRouteInteractionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val testName = TestName()

    @Test fun paperResetRejectsChangedHeadAfterPrimaryRecovery() =
        verify(paper = true, action = TurnAction.resetSession, changed = true)

    @Test fun glassResetCreatesSessionOnTheVerifiedPrimary() =
        verify(paper = false, action = TurnAction.resetSession, changed = false)

    @Test fun glassQueueRetryRejectsChangedInputAfterPrimaryRecovery() =
        verify(paper = false, action = TurnAction.retryTurn, changed = true)

    @Test fun paperQueueRetrySendsOnceOnTheVerifiedPrimary() =
        verify(paper = true, action = TurnAction.retryTurn, changed = false)

    @Test fun paperAppendRejectsChangedTargetAfterPrimaryRecovery() =
        verify(paper = true, action = TurnAction.editAndResend, changed = true)

    @Test fun glassAppendSendsOnceOnTheVerifiedPrimary() =
        verify(paper = false, action = TurnAction.editAndResend, changed = false)

    private fun verify(paper: Boolean, action: TurnAction, changed: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = UUID.randomUUID().toString()
        val primaryRecovered = AtomicBoolean(false)
        val preflightReached = CountDownLatch(1)
        val releasePreflight = CountDownLatch(1)
        val order = mutableListOf<String>()
        var operationId: String? = null
        var passed = false
        try {
            PocketStore(context, host).use { pocket ->
                GuardedTurnActionInteractionTest.Gateway(
                    host, holdReply = false, beforeActionRead = { reads ->
                        if (reads == 2) {
                            preflightReached.countDown()
                            check(releasePreflight.await(30, TimeUnit.SECONDS))
                        }
                    },
                    actionReadReply = {
                        if (primaryRecovered.get()) "200 OK" to snapshot(action, changed)
                        else "503 Service Unavailable" to JSONObject().put("code", "TEMPORARY_FAILURE")
                    },
                    actionPostReply = ::writeReply
                ).use { primary ->
                    GuardedTurnActionInteractionTest.Gateway(
                        host, holdReply = false, entry = "tailscale",
                        actionReadReply = { "200 OK" to snapshot(action, false) },
                        actionPostReply = ::writeReply
                    ).use { backup ->
                        try {
                            pocket.put("net_mode", "lan")
                            pocket.put("app_key", "r13-turn-route-fixture")
                            pocket.put("lan_base", primary.url)
                            pocket.put("tailscale_base", backup.url)
                            val endpoints = PocketHttp.candidateEndpoints(pocket)
                            assertEquals(listOf(primary.url, backup.url), endpoints.map { it.baseUrl })
                            endpoints.forEach { PocketHttp.rememberGatewayId(pocket, it, host) }
                            val client = TurnActionClient(context, pocket)
                            val continuity = ChatContinuity()
                            val confirmations = continuity.turnActionConfirmation
                            val finished = CopyOnWriteArrayList<JSONObject>()
                            val projection = chat().chatProjection()
                            val signal = projection.turnActionRefreshSignal(requireNotNull(projection.activeSession))
                            compose.setContent {
                                CompositionLocalProvider(
                                    LocalPaperJournal provides paper,
                                    LocalChatSurfaces provides if (paper) JournalChatSurfaces else GlassChatSurfaces,
                                    LocalReduceMotion provides true
                                ) {
                                    AgentPocketTheme(false) {
                                        ProvideTurnActions(SESSION, client, false, "mint", signal,
                                            finished = { finished += it }, confirmationState = confirmations) {
                                            NativeChatScreen(projection, resources, continuity, { intent ->
                                                if (intent is PocketIntent.SessionMenu) continuity.showHeaderMenu.value = intent.open
                                                true
                                            }, paper)
                                        }
                                    }
                                }
                            }
                            compose.onNodeWithContentDescription(context.getString(R.string.chat_topbar_more_actions)).performClick()
                            val row = hasText(context.getString(action.label)) and hasClickAction() and isEnabled()
                            compose.waitUntilAtLeastOneExists(row)
                            assertEquals(listOf("/turn-actions"), primary.actionReads.toList())
                            assertEquals(listOf("/turn-actions"), backup.actionReads.toList())
                            assertEquals(backup.url, pocket.get("last_good_base", ""))
                            order += "backup"

                            primaryRecovered.set(true)
                            PocketHttp.request(context, pocket, "GET", "/api/health?readonly=1", null)
                            assertEquals(primary.url, pocket.get("last_good_base", ""))
                            order += "primary"

                            compose.onNode(row).performScrollTo().performClick()
                            if (action != TurnAction.retryTurn) {
                                if (action == TurnAction.editAndResend) {
                                    compose.onNode(hasSetTextAction()).performTextReplacement("Edited on the action sheet")
                                }
                                compose.onNodeWithText(context.getString(android.R.string.ok), ignoreCase = true).performClick()
                            }
                            assertTrue("The recovered primary must receive a fresh action GET before POST",
                                preflightReached.await(12, TimeUnit.SECONDS))
                            val confirmation = compose.runOnIdle { requireNotNull(confirmations.current) }
                            operationId = confirmation.operationId
                            assertFalse(confirmation.hasAttempt)
                            assertTrue(primary.posts.isEmpty() && backup.posts.isEmpty())

                            // Another successful read can reprioritize the backup while this
                            // action's preflight is still waiting on the primary's response.
                            PocketHttp.requestOnce(context, pocket, endpoints[1], "/api/health?readonly=1", "GET", null)
                            PocketHttp.rememberSuccessfulRoute(pocket, endpoints[0], endpoints[1])
                            assertEquals(backup.url, pocket.get("last_good_base", ""))
                            order += "backup"
                            releasePreflight.countDown()

                            if (changed) {
                                val expired = context.getString(R.string.turn_actions_selection_expired)
                                compose.waitUntilAtLeastOneExists(hasText(expired))
                                assertTrue(confirmation.expired)
                                assertFalse(confirmation.hasAttempt)
                                assertEquals(0, primary.bodyBytes.get())
                            } else {
                                compose.waitUntil(timeoutMillis = 12_000) { primary.posts.isNotEmpty() && !confirmation.busy }
                                val body = primary.posts.single()
                                assertEquals(operationId, body.getString("operationId"))
                                assertEquals("old-head", body.getString("expectedTurnId"))
                                assertEquals(action.name, body.getString("action"))
                                assertFalse(body.has("turnId") || body.has("messageId"))
                                if (action == TurnAction.resetSession) {
                                    compose.waitUntil(timeoutMillis = 8_000) { finished.size == 1 }
                                    assertEquals(NEW_SESSION, finished.single().getJSONObject("session").getString("id"))
                                } else {
                                    assertFalse(body.getBoolean("revert"))
                                    assertFalse(body.has("confirmFileRevert"))
                                    assertEquals(TurnActionReceiptState.ACCEPTED, confirmation.receipt?.state)
                                }
                                if (action == TurnAction.editAndResend) {
                                    assertEquals("Edited on the action sheet", body.getString("text"))
                                }
                            }
                            assertEquals(listOf("/turn-actions", "/turn-actions"), primary.actionReads.toList())
                            assertEquals(listOf("/turn-actions"), backup.actionReads.toList())
                            assertEquals(0, backup.bodyBytes.get())
                            assertEquals(if (changed) 0 else 1, primary.posts.size)
                            passed = true
                        } finally {
                            releasePreflight.countDown()
                            val trace = JSONObject().put("method", testName.methodName)
                                .put("skin", if (paper) "paper" else "glass")
                                .put("action", action.name).put("targetChanged", changed)
                                .put("operationId", operationId).put("preferredRoute", JSONArray(order))
                                .put("primary", raw(primary)).put("backup", raw(backup)).put("passed", passed)
                            context.openFileOutput("r13-turn-route-${testName.methodName}.json", 0)
                                .bufferedWriter().use { it.write(trace.toString(2)) }
                        }
                    }
                }
            }
        } finally {
            releasePreflight.countDown()
            context.deleteDatabase(PairedHostRegistry.database(host))
        }
    }

    private fun raw(gateway: GuardedTurnActionInteractionTest.Gateway): JSONObject =
        JSONObject().put("endpoint", gateway.url).put("requests", JSONArray(gateway.requests)).put("actionReads", JSONArray(gateway.actionReads))
            .put("postBodies", JSONArray(gateway.posts)).put("bodyBytes", gateway.bodyBytes.get())

    private fun snapshot(action: TurnAction, changed: Boolean): JSONObject {
        val head = if (changed && action == TurnAction.resetSession) "different-head" else "old-head"
        val messageId = if (changed && action == TurnAction.editAndResend) "different-user" else "original-user"
        val text = if (changed && action == TurnAction.retryTurn) "Different prompt" else "Original prompt"
        val mode = if (action == TurnAction.resetSession) "newSession" else "queue"
        return JSONObject("""{"expectedTurnId":"$head","input":{"messageId":"$messageId","text":"$text"},
            "turnActions":{"${action.name}":{"supported":true,"available":true,"mode":"$mode"}}}""")
    }

    private fun writeReply(body: JSONObject): JSONObject =
        JSONObject().put("operationId", body.getString("operationId")).apply {
            if (body.getString("action") == "resetSession") put("session", JSONObject().put("id", NEW_SESSION))
            else put("operation", JSONObject().put("operationId", "ta-r13").put("sessionId", SESSION)
                .put("receiptState", "queued"))
        }

    private fun chat() = AgentPocketUiState(
        activeSession = PocketModels.SessionItem().apply {
            id = SESSION
            agent = "codex"
            writable = true
            status = "idle"
            capabilities.add("turnActions")
        },
        connMeta = PocketModels.ConnectionMeta().apply { online = true },
        chatStatus = "idle",
        mapData = PocketModels.buildMapFromMessages(SESSION, emptyList())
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
        const val SESSION = "codex:route-menu"
        const val NEW_SESSION = "codex:route-new-session"
    }
}
