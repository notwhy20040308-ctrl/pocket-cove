package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamPlatformActionTest {
    @Before fun setUp() {
        PocketExtensionRegistry.clearForTest()
        PocketExtensionRegistry.registerChatPlatform(
            fakeRemotePlatformExtension(
                platformId = "remote-ext",
                aliases = setOf("aistudio"),
                remoteTurnPolicy = FakeRemoteTurnPolicy(),
            )
        )
    }

    @After fun tearDown() {
        PocketExtensionRegistry.clearForTest()
    }

    @Test fun extensionMetadataOffersOnlyTheDeclaredActions() {
        val policy = policy(" remote-ext ")
        val reply = node(role = "assistant").apply {
            meta = JSONObject("""{"remote":{"turn_index":7,"availableActions":["edit","unknown"]}}""")
        }
        val target = requireNotNull(policy.remoteTarget(reply))
        val inner = (target as ExtensionRemoteTurnTargetWrapper).delegate as FakeRemoteTurnTarget
        assertEquals(7, inner.nativeIndex)
        assertEquals(setOf(RemoteTurnAction.EDIT), target.authorized)
        assertEquals(RemoteTurnAction.entries.toSet(), target.supported)
        assertFalse(policy.queryGatewayActions(node()))
        assertFalse(policy.openInspectorForEdit(node(), listOf("turnActions")))
    }

    @Test fun extensionActionsRespectWriteabilityConnectivityAndReceipts() {
        val user = node().apply { meta = JSONObject("""{"turnIndex":7,"actions":["edit","delete"]}""") }
        val reply = node(role = "assistant").apply {
            meta = JSONObject("""{"turnIndex":8,"actions":["edit","delete","rerun"]}""")
        }
        val policy = policy("remote-ext")
        val userTarget = requireNotNull(policy.remoteTarget(user))
        assertEquals(setOf(RemoteTurnAction.EDIT, RemoteTurnAction.DELETE), userTarget.authorized)
        assertEquals(RemoteTurnAction.entries.toSet(), policy.remoteTarget(reply)?.authorized)
        val offline = policy("remote-ext", online = false)
        val readOnly = policy("remote-ext", writable = false)
        assertEquals(userTarget, offline.remoteTarget(user))
        assertEquals(RemoteTurnBlock.OFFLINE, offline.remoteActionBlock(userTarget, RemoteTurnAction.DELETE))
        assertEquals(RemoteTurnBlock.READ_ONLY, readOnly.remoteActionBlock(userTarget, RemoteTurnAction.EDIT))
        assertNull(policy.remoteTarget(user.apply { status = "accepted" }))
        assertNull(policy.remoteTarget(node().apply { meta = JSONObject("""{"actions":["delete"]}""") }))
        val revoked = requireNotNull(policy.remoteTarget(node().apply { meta = JSONObject("""{"turnIndex":7,"actions":[]}""") }))
        assertEquals(RemoteTurnBlock.WITHDRAWN, policy.remoteActionBlock(revoked, RemoteTurnAction.DELETE))
    }

    @Test fun aNewRegistrationRoutesAllThreeActionsThroughTheSharedScreenController() {
        val calls = mutableListOf<RemoteTurnRequest>()
        var reply = RemoteTurnStatus.COMPLETED
        val native = object : RemoteTurnPolicy {
            override fun target(node: PocketModels.TurnNode): ExampleTarget? = node.meta?.let { meta ->
                ExampleTarget(node.id, meta.getString("sourceRecord"), meta.getBoolean("mayRemove"), node.fullText)
            }

            override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean =
                target is ExampleTarget && history.turns.singleOrNull { it.id == target.id }?.let(::target) == target

            override fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
                previous is ExampleTarget && current is ExampleTarget && previous.nativeRecord == current.nativeRecord

            override fun submit(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) {
                calls.add(request)
                finished(RemoteTurnReceipt(reply))
            }
        }
        val registry = ChatPlatformRegistry(mapOf("example" to ChatPlatformPolicy(remoteTurns = native)))
        val session = PocketModels.SessionItem().apply {
            id = "example:fixture"
            agent = " EXAMPLE "
            status = "idle"
            writable = true
        }
        fun history(text: String, mayRemove: Boolean, messageId: String = "m1") = PocketModels.ConversationMapData().apply {
            sessionId = session.id
            turns.add(node(role = "assistant").apply {
                id = messageId
                fullText = text
                meta = JSONObject().put("sourceRecord", "native-record-A").put("mayRemove", mayRemove)
            })
        }
        val original = AgentPocketUiState(activeSession = session, mapData = history("Original", true))
        val projection = original.chatProjection()
        var live = projection
        val continuity = ChatContinuity()
        val actions = ChatPortActions.fromDispatch { error("Example uses its own transport") }
        val orchestrator = ChatPortOrchestrator(session.id, resources, continuity, projection, actions)
        val search = InChatSearchController(false, "", emptyList(), -1, emptySet(), null, {}, {}, {}, {}, {}, {}, {})
        val controller = ChatScreenController(projection, orchestrator, "", {}, search, registry, { live }, receiptClock = { 0L })
        val message = original.mapData.turns.single()
        for (action in RemoteTurnAction.entries) {
            controller.selectRemoteTurnAction(message, action)
            val opened = requireNotNull(continuity.chatPanels.remoteTurnConfirmation)
            if (action != RemoteTurnAction.RERUN) controller.confirmRemoteTurn(opened, "Modified")
            controller.dismissRemoteTurn(opened)
        }
        assertEquals(RemoteTurnAction.entries, calls.map { it.action })
        assertEquals(listOf(null, "Modified", null), calls.map { it.text })
        assertTrue(calls.all { it.sessionId == session.id && (it.target as ExampleTarget).nativeRecord == "native-record-A" })

        controller.selectRemoteTurnAction(message, RemoteTurnAction.DELETE)
        controller.reselectRemoteTurn(requireNotNull(continuity.chatPanels.remoteTurnConfirmation))
        controller.selectRemoteTurnAction(message, RemoteTurnAction.DELETE)
        val stale = requireNotNull(continuity.chatPanels.remoteTurnConfirmation)
        live = original.copy(mapData = history("Original", false)).chatProjection()
        controller.observeRemoteTurnConfirmation()
        live = projection
        controller.confirmRemoteTurn(stale, null)
        assertEquals(3, calls.size)
        assertEquals(RemoteTurnBlock.EXPIRED, controller.remoteTurnBlock(stale))
        controller.dismissRemoteTurn(stale)

        reply = RemoteTurnStatus.UNKNOWN
        controller.selectRemoteTurnAction(message, RemoteTurnAction.RERUN)
        controller.reselectRemoteTurn(requireNotNull(continuity.chatPanels.remoteTurnConfirmation))
        controller.selectRemoteTurnAction(message, RemoteTurnAction.RERUN)
        val unknown = requireNotNull(continuity.chatPanels.remoteTurnConfirmation)
        assertEquals(4, calls.size)
        assertFalse(controller.canReadRemoteTurn(unknown))
        controller.reselectRemoteTurn(unknown)
        assertSame(unknown, continuity.chatPanels.remoteTurnConfirmation)
        controller.dismissRemoteTurn(unknown)
        live = original.copy(mapData = history("Revision in a new host row", true, "new-host-id")).chatProjection()
        controller.selectRemoteTurnAction(live.mapData.turns.single(), RemoteTurnAction.RERUN)
        assertSame(unknown, continuity.chatPanels.remoteTurnConfirmation)
        controller.readRemoteTurnReceipt(unknown)
        controller.confirmRemoteTurn(unknown, null)
        assertEquals(4, calls.size)
        assertTrue(TurnInspectorPolicy(registry.resolve("unregistered"), true, true, false, false).queryGatewayActions(node()))
    }

    private data class ExampleTarget(val id: String, val nativeRecord: String, val mayRemove: Boolean, val text: String) : RemoteTurnTarget {
        override val supported = RemoteTurnAction.entries.toSet()
        override val authorized = if (mayRemove) supported else supported - RemoteTurnAction.DELETE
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

    @Test fun legacyPermissionsResolveFromTheSessionPrefix() {
        val registry = ChatPlatformRegistry.Native
        assertEquals(ComposerPermissionPlatform.CODEX, registry.permissions(null, "Codex:fixture"))
        assertEquals(ComposerPermissionPlatform.ANTIGRAVITY, registry.permissions("antigravity", "fixture"))
        assertNull(registry.permissions("lumi", "fixture"))
        assertNull(registry.permissions("aistudio", "fixture"))
    }

    @Test fun anAvailableLegacyEditCannotMaskAGatewayActionOrItsDisabledReason() {
        val node = node()
        val policy = policy("codex", canInPlaceEdit = true)
        assertTrue(policy.openInspectorForEdit(node, listOf("turnActions")))
        assertTrue(policy.queryGatewayActions(node))
        assertEquals(
            listOf(TurnInspectorAction.COPY, TurnInspectorAction.QUOTE, TurnInspectorAction.EDIT_IN_PLACE),
            policy.dockActions(node, hasQuestionAnswer = false, hasCopyText = true, gatewayCoversResend = false)
        )
        assertEquals(
            listOf(TurnInspectorAction.COPY, TurnInspectorAction.QUOTE),
            policy.dockActions(node, hasQuestionAnswer = false, hasCopyText = true, gatewayCoversResend = true)
        )
    }

    @Test fun receiptAndRecallStayAvailableWhileRemoteTurnActionsArePending() {
        val queued = node(status = "queued", operation = "op-1")
        val uncertain = node(status = "uncertain", operation = "op-2")
        val policy = policy("codex", canInPlaceEdit = true)
        assertFalse(policy.queryGatewayActions(queued))
        assertFalse(policy.openInspectorForEdit(queued, listOf("turnActions")))
        assertTrue(policy.canRecall(queued))
        assertTrue(policy.hasUncertainReceipt(uncertain))
        assertFalse(policy.canRecall(uncertain))
        assertTrue(TurnInspectorAction.CHECK_RECEIPT in policy.dockActions(uncertain, false, true, true))
    }

    @Test fun retryAndFileRestoreKeepTheConfirmedRequestAcrossARemount() {
        val rollback = confirmation(TurnAction.rollbackTurn, "native")
        assertFalse(rollback.sending)
        assertTrue(rollback.willRevertNow)
        val state = TurnActionConfirmationState().apply { current = rollback }
        val first = rollback.request()
        assertTrue(first.getBoolean("confirmFileRevert"))
        assertEquals("head", first.getString("expectedTurnId"))
        val resumed = requireNotNull(state.current).request()
        val json = kotlinx.serialization.json.Json
        assertEquals(json.parseToJsonElement(first.toString()), json.parseToJsonElement(resumed.toString()))
        assertEquals("op-1", resumed.getString("operationId"))

        assertTrue(confirmation(TurnAction.retryTurn, "queue").sending)
        val reverting = confirmation(TurnAction.retryTurn, "revertAndResend")
        assertFalse(reverting.sending)
        assertTrue(reverting.request().getBoolean("confirmFileRevert"))
    }

    private fun confirmation(action: TurnAction, mode: String): TurnActionConfirmation {
        val data = JSONObject("""{
            "expectedTurnId":"head", "input":{"messageId":"m1","text":"Original input"}, "turnActions":{
                "${action.name}":{"supported":true, "available":true, "mode":"$mode"}
            }, "rollbackPreview":{"fileChanges":[{"path":"App.kt","action":"modify"}]}
        }""")
        return TurnActionConfirmation(JSONObject()
            .put("session", "codex:fixture")
            .put("messageId", "m1")
            .put("op", "op-1")
            .put("action", action.name)
            .put("snapshot", data)
            .toString())
    }

    private fun policy(
        agent: String,
        online: Boolean = true,
        writable: Boolean = true,
        canInPlaceEdit: Boolean = false
    ) = TurnInspectorPolicy(ChatPlatformRegistry.Native.resolve(agent), online, writable, canInPlaceEdit, true)

    private fun node(
        role: String = "user",
        status: String = "final",
        operation: String = ""
    ) = PocketModels.TurnNode().apply {
        id = "m1"
        turnIndex = 3
        fullText = "Synthetic turn"
        this.role = role
        this.status = status
        operationId = operation
    }
}
