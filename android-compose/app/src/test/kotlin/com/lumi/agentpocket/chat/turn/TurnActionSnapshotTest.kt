package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TurnActionSnapshotTest {
    @Before fun setUp() {
        PocketExtensionRegistry.clearForTest()
    }

    @After fun tearDown() {
        PocketExtensionRegistry.clearForTest()
    }
    @Test fun onlyAvailableDeclaredActionsCanBuildARequest() {
        val snapshot = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"head","turnActions":{
            "editAndResend":{"supported":true,"available":true},
            "rollbackTurn":{"supported":true,"available":false},
            "resetSession":{"available":true}},"input":{"messageId":"older","text":"original"}}"""))
        assertEquals(listOf(TurnAction.editAndResend), snapshot.available)
        assertEquals("original", snapshot.text)
        val body = snapshot.request(TurnAction.editAndResend, "operation1", "older", "  revised  ")
        assertEquals("head", body.getString("expectedTurnId"))
        assertEquals("older", body.getString("messageId"))
        assertEquals("  revised  ", body.getString("text"))
        assertEquals("operation1", body.getString("operationId"))
        assertThrows(IllegalArgumentException::class.java) {
            snapshot.request(TurnAction.rollbackTurn, "operation2", null, "")
        }
    }

    @Test fun emptySessionPreservesExplicitNullGuard() {
        val snapshot = TurnActionSnapshot(JSONObject("""{"expectedTurnId":null,"turnActions":{
            "resetSession":{"supported":true,"available":true}}}"""))
        val body = snapshot.request(TurnAction.resetSession, "operation1", null, "")
        assertTrue(body.has("expectedTurnId") && body.isNull("expectedTurnId"))
        assertFalse(body.has("messageId") || body.has("text"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/codex%3Afixture/turn-actions"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/codex%3Afixture/turn-actions?extra=1"))
    }

    @Test fun revertAndResendPreviewParsesFilesAndForwardsConfirmFlags() {
        val snapshot = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"ag-2:5","turnActions":{
            "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"},
            "rollbackTurn":{"supported":true,"available":true,"mode":"native"}},
            "rollbackPreview":{"removedStepCount":3,"fileChanges":[{"path":"demo/App.kt","action":"modify"}]},
            "input":{"messageId":"ag-2","text":"wrong prompt"}}"""))
        assertTrue(snapshot.isRevertAndResend(TurnAction.editAndResend))
        assertEquals(3, snapshot.removedStepCount)
        assertEquals(listOf(RollbackFileChange("demo/App.kt", "modify")), snapshot.fileChanges)

        val revertEdit = snapshot.request(TurnAction.editAndResend, "op-revert", "ag-2", "fixed prompt", revert = true, confirmFileRevert = true)
        assertEquals(true, revertEdit.getBoolean("revert"))
        assertEquals(true, revertEdit.getBoolean("confirmFileRevert"))
        assertEquals("fixed prompt", revertEdit.getString("text"))

        val appendEdit = snapshot.request(TurnAction.editAndResend, "op-append", "ag-2", "append prompt", revert = false, confirmFileRevert = false)
        assertEquals(false, appendEdit.getBoolean("revert"))
        assertFalse(appendEdit.has("confirmFileRevert"))
    }

    @Test fun supportedUnavailableCapabilitiesKeepReasonsAndFormatSummary() {
        val runningSnapshot = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"head","turnActions":{
            "retryTurn":{"supported":true,"available":false,"reason":"请等当前轮次完成","mode":"queue"},
            "editAndResend":{"supported":true,"available":false,"reason":"请等当前轮次完成","mode":"queue"},
            "rollbackTurn":{"supported":true,"available":false,"reason":"请等当前轮次完成","mode":"native"},
            "resetSession":{"supported":true,"available":true,"mode":"newSession"}}}"""))

        assertTrue(runningSnapshot.available.none { it != TurnAction.resetSession })
        assertEquals(
            listOf(TurnAction.retryTurn, TurnAction.editAndResend, TurnAction.rollbackTurn),
            runningSnapshot.bubbleCapabilities.map { it.action }
        )
        assertEquals("请等当前轮次完成", runningSnapshot.reasonOf(TurnAction.rollbackTurn))
        assertEquals("请等当前轮次完成", runningSnapshot.reasonOf(TurnAction.editAndResend))

        val labels = mapOf(
            TurnAction.retryTurn to "Retry",
            TurnAction.editAndResend to "Edit",
            TurnAction.rollbackTurn to "Rollback",
            TurnAction.resetSession to "Reset"
        )
        val allSameSummary = formatTurnActionUnavailableSummary(
            capabilities = runningSnapshot.bubbleCapabilities,
            labelOf = { labels.getValue(it) },
            genericReason = "Unavailable",
            formatAll = { "All unavailable: $it" },
            formatItem = { actionLabels, reason -> "$actionLabels: $reason" }
        )
        assertEquals("All unavailable: 请等当前轮次完成", allSameSummary)

        val partialSnapshot = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"head","turnActions":{
            "retryTurn":{"supported":true,"available":false,"reason":"Only latest turn","mode":"queue"},
            "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"},
            "rollbackTurn":{"supported":true,"available":true,"mode":"native"},
            "resetSession":{"supported":false,"available":false,"reason":"Unsupported","mode":"none"}}}"""))
        val partialSummary = formatTurnActionUnavailableSummary(
            capabilities = partialSnapshot.bubbleCapabilities,
            labelOf = { labels.getValue(it) },
            genericReason = "Unavailable",
            formatAll = { "All unavailable: $it" },
            formatItem = { actionLabels, reason -> "$actionLabels: $reason" }
        )
        assertEquals("Retry: Only latest turn", partialSummary)
        assertThrows(IllegalArgumentException::class.java) {
            runningSnapshot.request(TurnAction.rollbackTurn, "op-blocked", "m-1", "")
        }
    }

    @Test fun turnActionHostCacheInvalidatesWhenRefreshSignalChanges() {
        val host = TurnActionHost(TurnActionClient { _, _, _ -> JSONObject() }) {}
        val runningSignal = TurnActionRefreshSignal(running = true, currentTurnId = "t1", queuedCount = 0,
            chatLoadedNonce = 1L, platformAgent = "codex")
        val idleSignal = runningSignal.copy(running = false)
        val snap = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"t1","turnActions":{
            "rollbackTurn":{"supported":true,"available":false,"reason":"请等当前轮次完成"}}}"""))

        host.rememberSnapshot("codex:s1", "m1", snap, runningSignal)
        assertSame(snap, host.peek("codex:s1", "m1", runningSignal))
        assertNull(host.peek("codex:s1", "m1", idleSignal))
        assertSame(snap, host.peek("codex:s1", "m1", platformAgent = "codex"))
        assertNull(host.peek("codex:s1", "m1", platformAgent = "aistudio"))
    }

    @Test fun coldReadOnlyDirectoryCombinesRegisteredMenuSupportWithActualAccess() {
        PocketExtensionRegistry.registerChatPlatform(
            fakeRemotePlatformExtension(
                platformId = "declared-ext",
                opensRemoteModelControls = false,
                declaresGatewayTurnActions = true,
            )
        )
        PocketExtensionRegistry.registerChatPlatform(
            fakeRemotePlatformExtension(
                platformId = "specialized-ext",
                opensRemoteModelControls = true,
                remoteTurnPolicy = FakeRemoteTurnPolicy(),
            )
        )
        val native = ChatPlatformRegistry.Native
        for (agent in listOf("codex", "antigravity", "declared-ext")) {
            val offline = directorySignal(agent)
            assertFalse(offline.writable)
            assertEquals(setOf("read", "observe"), offline.capabilities)
            assertEquals(TurnActionAccessBlock.OFFLINE, offline.accessBlock)
            assertTrue(offline.sessionMenuSupport(native).hasActionContext(hasObservedActions = false))
            assertEquals(TurnActionAccessBlock.READ_ONLY, offline.copy(online = true).accessBlock)
            assertFalse(native.resolve(agent).hasGatewayTurnActions(offline.capabilities))
        }

        val unknown = directorySignal("new-platform")
        val undeclared = unknown.sessionMenuSupport(native)
        assertFalse(undeclared.hasActionContext(hasObservedActions = false))
        assertTrue(undeclared.hasActionContext(hasObservedActions = true))
        assertTrue(unknown.copy(capabilities = setOf("turnActions")).sessionMenuSupport(native)
            .hasActionContext(hasObservedActions = false))

        val onlyDeclaration = ChatPlatformRegistry(mapOf("new-platform" to ChatPlatformPolicy(declaresGatewayTurnActions = true)))
        assertTrue(unknown.sessionMenuSupport(onlyDeclaration).hasActionContext(hasObservedActions = false))
        assertFalse(onlyDeclaration.resolve("new-platform").hasGatewayTurnActions(unknown.capabilities))

        val dedicated = directorySignal("specialized-ext").copy(capabilities = setOf("turnActions"))
        assertEquals(GatewayTurnActionMenuSupport.SPECIALIZED, dedicated.sessionMenuSupport(native))
        assertFalse(dedicated.sessionMenuSupport(native).hasActionContext(hasObservedActions = true))
    }

    @Test fun theLatestProjectedPlatformAndAccessInvalidateOldGenericSelections() {
        val initial = directorySignal("codex", writable = true, online = true)
        var live = initial
        var selected: TurnActionConfirmation? = null
        val host = TurnActionHost(TurnActionClient { _, _, _ -> error("Opening a confirmation performs no request") },
            currentRefresh = { live }, onSelect = { selected = it })
        val selection = """{"session":"same-session","action":"rollbackTurn","op":"intent","snapshot":{
            "expectedTurnId":"last","turnActions":{"rollbackTurn":{"supported":true,"available":true}}}}"""
        assertTrue(host.select(selection, initial))
        val confirmation = requireNotNull(selected)

        live = directorySignal("aistudio", writable = true, online = true)
        assertEquals(initial, live.copy(platformAgent = initial.platformAgent))
        assertFalse(host.select(selection, initial))
        assertFalse(confirmation.allowsSubmission(live))
        confirmation.expireIfOutdated(live)
        selected = null

        live = directorySignal("codex", online = true)
        assertFalse(host.select(selection, live))
        assertNull(selected)
        live = initial
        assertFalse(confirmation.allowsSubmission(live))
        assertTrue(host.select(selection, live))
        assertTrue(requireNotNull(selected).allowsSubmission(live))
    }

    private fun directorySignal(agent: String, writable: Boolean = false, online: Boolean = false): TurnActionRefreshSignal {
        val directory = JSONObject("""{"capabilities":["read","observe"]}""").put("agent", agent).put("writable", writable)
        if (writable) directory.getJSONArray("capabilities").put("send").put("turnActions")
        val state = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply {
                id = "same-session"
                this.agent = directory.getString("agent")
                this.writable = directory.getBoolean("writable")
                capabilities.addAll(PocketModels.sessionCapabilities(directory))
            },
            connMeta = PocketModels.ConnectionMeta().apply { this.online = online }
        ).chatProjection()
        return state.turnActionRefreshSignal(requireNotNull(state.activeSession))
    }

    @Test fun aNativeReplyAndUserUseTheSameTurnAndOnlyTheUserBindsItsClickedInput() {
        val map = history(
            row("earlier", "user", "different-turn"),
            row("input-a", "user"),
            row("reply", "assistant"),
            row("later", "user", "another-turn")
        )
        val anchor = TurnActionAnchor(turnId = TURN)
        assertEquals(TurnActionTargetResolution.Resolved(anchor, null), resolveTurnActionTarget(SESSION, map.turns[2], map))
        assertEquals(TurnActionTargetResolution.Resolved(anchor, "input-a"), resolveTurnActionTarget(SESSION, map.turns[1], map))
        val snapshot = TurnActionSnapshot(input("input-a"))
        assertTrue(snapshot.binds(anchor, "input-a"))
        assertFalse(snapshot.binds(anchor, "earlier"))
        assertEquals("guard-for-head", snapshot.data.getString("expectedTurnId"))
    }

    @Test fun systemContinuationAndForeignOrMalformedTargetsHaveNoAnchor() {
        val map = history(
            row("earlier", "user", "earlier-turn"),
            row("system-reply", "assistant", null).put("turnIndex", 1)
                .put("meta", JSONObject().put("turnId", "stale-metadata")),
            row("legacy-user", "user", null),
            row("malformed", "user", "bad\u0001id")
        )
        assertEquals(TurnActionTargetResolution.MissingTurnId, resolveTurnActionTarget(SESSION, map.turns[1], map))
        assertEquals(TurnActionTargetResolution.Resolved(TurnActionAnchor(messageId = "legacy-user"), "legacy-user"),
            resolveTurnActionTarget(SESSION, map.turns[2], map))
        assertEquals(TurnActionTargetResolution.NotFound, resolveTurnActionTarget(SESSION, map.turns[3], map))
        assertEquals(TurnActionTargetResolution.NotFound, resolveTurnActionTarget("foreign", map.turns[0], map))
    }

    @Test fun onlySameTurnCandidatesAreSelectableAndLocalRowsSupplyLabelsWithoutPagination() {
        val wire = ambiguous("input-a", "input-a", "input-b")
        val snapshot = TurnActionSnapshot(wire)
        val candidates = snapshot.candidatesFor(TURN)
        assertEquals(listOf("input-a", "input-b"), candidates.map { it.messageId })
        assertFalse(snapshot.binds(TurnActionAnchor(TURN)))
        val map = history(
            row("input-a", "user").put("text", "First steer"),
            row("input-b", "user", "wrong-turn").put("text", "Unrelated"),
            row("unlisted", "user").put("text", "Not a candidate")
        )
        val labeled = candidates.withLocalLabels(SESSION, map)
        assertEquals(listOf("First steer", ""), labeled.map { it.previewText })
        assertEquals(candidates, candidates.withLocalLabels("foreign", map))
        val entries = wire.getJSONObject("selection").getJSONArray("candidates")
        entries.getJSONObject(2).put("turnId", "wrong-turn")
        assertTrue(TurnActionSnapshot(wire).candidatesFor(TURN).isEmpty())
        assertTrue(TurnActionSnapshot(ambiguous("input-a", "input-a")).candidatesFor(TURN).isEmpty())
    }

    @Test fun aSoleRolloutAliasBindsOnlyWithTheSameOriginalTextAndNoOtherLocalInputForTheTurn() {
        val snapshot = TurnActionSnapshot(input("native-input", text = "Aliased input"))
        val displayed = row("exported", "user").put("text", "Aliased input")
        val source = TurnActionSource("exported", "user")
        val native = TurnActionAnchor(TURN)
        assertTrue(snapshot.bindsSource(native, source, SESSION, history(displayed)))
        assertFalse(snapshot.bindsSource(native, source, SESSION, history(displayed, row("other-input", "user"))))
        assertFalse(snapshot.bindsSource(native, source, SESSION, history(row("exported", "user"))))
        assertFalse(snapshot.bindsSource(TurnActionAnchor(TURN, "native-input"), source, SESSION, history(displayed)))
    }

    @Test fun nativeConfirmationPreflightsAndPostsTheCompleteAnchorOnTheSameTransport() {
        for (anchor in listOf(TurnActionAnchor(TURN), TurnActionAnchor(TURN, "input-b"))) {
            val calls = mutableListOf<Pair<String, String>>()
            val posts = mutableListOf<JSONObject>()
            val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
            val wire = input(anchor.messageId ?: "input-a", text = "")
            val client = TurnActionClient { method, path, payload ->
                calls += method to path
                when {
                    path == HEALTH -> gateway(176)
                    method == "GET" -> wire
                    else -> {
                        val posted = requireNotNull(payload)
                        posts += posted
                        JSONObject().put("operationId", posted.getString("operationId")).put("rolledBack", true)
                    }
                }
            }
            val confirmation = confirmation(anchor, client.read(SESSION, anchor).data, signal)
            assertTrue(confirmation.hasFileReverts)
            assertNotNull(client.submitConfirmed(confirmation, { signal }, { true }))
            assertEquals(listOf("GET" to (PATH + anchor.queryString()), "GET" to HEALTH,
                "GET" to (PATH + anchor.queryString()), "GET" to HEALTH, "POST" to PATH), calls)
            val sent = posts.single()
            assertEquals("guard-for-head", sent.getString("expectedTurnId"))
            assertEquals(TURN, sent.getString("turnId"))
            if (anchor.messageId == null) assertFalse(sent.has("messageId")) else assertEquals(anchor.messageId, sent.getString("messageId"))
            assertTrue(sent.getBoolean("confirmFileRevert"))
            assertEquals("original-operation", sent.getString("operationId"))
            assertNull(client.submitConfirmed(confirmation, { signal }, { true }))
            assertEquals(1, posts.size)
        }
    }

    @Test fun anOldOrUnknownGatewayCannotAuthorizeNativeWritesEvenWhenItReturnsTheLatestInput() {
        for (health in listOf(gateway(175), JSONObject(), gateway(176).put("app", "other-service"))) {
            val calls = mutableListOf<String>()
            val anchor = TurnActionAnchor(TURN)
            val client = TurnActionClient { method, path, _ ->
                assertEquals("GET", method)
                calls += path
                if (path == HEALTH) health else input("wrong-latest")
            }
            assertThrows(TurnActionContractUnavailable::class.java) { client.read(SESSION, anchor) }
            val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
            val selectedUnderNewerGateway = confirmation(anchor, input("input-a"), signal)
            assertThrows(TurnActionContractUnavailable::class.java) {
                client.submitConfirmed(selectedUnderNewerGateway, { signal }, { true })
            }
            assertFalse(selectedUnderNewerGateway.hasAttempt)
            assertEquals(listOf(PATH + anchor.queryString(), HEALTH, PATH + anchor.queryString(), HEALTH), calls)
        }
    }

    @Test fun nativeReadFailoverKeepsThePostOnTheRouteThatVerifiedTheSelectionAndDoesNotReplayIt() {
        val anchor = TurnActionAnchor(TURN)
        val reads = mutableListOf<String>()
        val posts = mutableListOf<String>()
        val first: (String, String, JSONObject?) -> JSONObject = { method, path, _ ->
            assertEquals("GET", method)
            reads += "first $path"
            throw java.io.IOException("Route could not connect")
        }
        val verified: (String, String, JSONObject?) -> JSONObject = { method, path, _ ->
            if (method == "POST") {
                posts += path
                throw java.io.IOException("Response was interrupted after POST")
            }
            reads += "verified $path"
            if (path == HEALTH) gateway(176) else input("input-a")
        }
        val client = TurnActionClient(
            request = { _, _, _ -> error("Native operation must use its verified route") },
            routes = { listOf(TurnActionRoute(first), TurnActionRoute(verified),
                TurnActionRoute { _, _, _ -> error("POST must not be replayed") }) }
        )
        val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
        val choice = confirmation(anchor, client.read(SESSION, anchor).data, signal)
        assertThrows(java.io.IOException::class.java) { client.submitConfirmed(choice, { signal }, { true }) }
        val query = PATH + anchor.queryString()
        assertEquals(List(2) { listOf("first $query", "verified $query", "verified $HEALTH") }.flatten(), reads)
        assertEquals(listOf(PATH), posts)
        assertTrue(choice.hasAttempt)
    }

    @Test fun changedMissingAmbiguousOrMismatchedPreflightNeverWrites() {
        val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
        val anchor = TurnActionAnchor(TURN, "input-b")
        val previous = input("input-b")
        for (wire in listOf(
            input("input-a"), input("input-b", "Changed text"),
            input("input-b").put("expectedTurnId", "new-guard"),
            input("input-b").apply { remove("input") }, ambiguous("input-a", "input-b"),
            input("input-b").put("rollbackPreview", JSONObject("""{"fileChanges":[{"path":"new.txt"}]}"""))
        )) {
            val client = TurnActionClient { method, path, _ ->
                assertEquals("GET", method)
                if (path == HEALTH) gateway(176) else {
                    assertEquals(PATH + anchor.queryString(), path)
                    wire
                }
            }
            val old = confirmation(anchor, previous, signal)
            assertNull(client.submitConfirmed(old, { signal }, { true }))
            assertTrue(old.expired)
            assertFalse(old.hasAttempt)
        }
    }

    @Test fun everySelectorCarriesLiveWritePermissionPastPreflightAndLatchesWithdrawal() {
        for (anchor in listOf(TurnActionAnchor(TURN), TurnActionAnchor(TURN, "input-b"),
            TurnActionAnchor(messageId = "input-b"), TurnActionAnchor())) {
            val initial = TurnActionRefreshSignal(false, "head", 0, 1L, chatOpenNonce = 4)
            val reads = mutableListOf<String>()
            var live = initial
            var permitReached = false
            val wire = input("input-b")
            val route = TurnActionRoute(
                read = { path -> reads += path; if (path == HEALTH) gateway(176) else wire },
                post = { _, _, permit ->
                    permitReached = true
                    assertTrue("The same prepared first attempt can write", permit.asBoolean)
                    live = initial.copy(writable = false)
                    assertFalse(permit.asBoolean)
                    live = initial
                    assertFalse(permit.asBoolean)
                    throw PocketHttp.WriteNotAuthorized()
                }
            )
            val client = TurnActionClient(
                request = { _, path, _ ->
                    reads += path
                    throw PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
                },
                routes = { listOf(route) }
            )
            val choice = confirmation(anchor, wire, initial)
            assertThrows(PocketHttp.WriteNotAuthorized::class.java) {
                client.submitConfirmed(choice, { live }, { true })
            }
            assertTrue(permitReached)
            assertTrue(choice.expired)
            assertTrue(choice.needsReceipt)
            choice.recordReceipt(client.lookupReceipt(choice))
            assertTrue(choice.canReselectAfterMissing)
            assertFalse(choice.allowsSubmission(live))
            assertNull(client.submitConfirmed(choice, { live }, { true }))
            assertEquals(listOf(PATH + anchor.queryString()) + listOfNotNull(HEALTH.takeIf { anchor.turnId != null }) +
                "/api/operations/original-operation", reads)
        }
    }

    @Test fun originalVisitAndOriginalConfirmationMustStillOwnTheBodyWrite() {
        val original = TurnActionRefreshSignal(false, "head", 0, 1L, chatOpenNonce = 8)
        val wire = input("input-b")
        for (reentered in listOf(false, true)) {
            var live = original
            var owner = true
            val route = TurnActionRoute(
                read = { wire },
                post = { _, _, permit ->
                    assertTrue(permit.asBoolean)
                    if (reentered) live = original.copy(chatOpenNonce = 9) else owner = false
                    assertFalse(permit.asBoolean)
                    owner = true
                    live = original
                    assertFalse(permit.asBoolean)
                    throw PocketHttp.WriteNotAuthorized()
                }
            )
            val client = TurnActionClient({ _, _, _ -> wire }, { listOf(route) })
            val choice = confirmation(TurnActionAnchor(), wire, original)
            assertThrows(PocketHttp.WriteNotAuthorized::class.java) {
                client.submitConfirmed(choice, { live }, { owner })
            }
            assertTrue(choice.expired)
        }
    }

    @Test fun sourceRebindingInvalidatesAnOpenConfirmationEvenWhenTheHostRefreshFieldsDoNotChange() {
        fun signal(turnId: String) = TurnActionRefreshSignal(false, "head", 0, 1L).apply {
            history = history(row("reply", "assistant", turnId))
        }
        val initial = signal(TURN)
        val rebound = signal("changed-turn")
        assertEquals(initial, rebound)
        val original = confirmation(TurnActionAnchor(TURN), input("input-a"), initial, source = "reply")
        assertTrue(original.allowsSubmission(initial))
        val client = TurnActionClient { _, _, _ -> error("The current reply no longer names the confirmed turn") }
        assertNull(client.submitConfirmed(original, { rebound }, { true }))
        assertFalse(original.allowsSubmission(initial))
    }

    @Test fun cacheKeysIncludeTheSessionAndBothAnchorFieldsAndRejectLateReads() {
        val shared = TurnActionConfirmationState()
        val client = TurnActionClient { _, _, _ -> error("Only cached snapshots are inspected") }
        val first = TurnActionHost(client, cache = shared.snapshotCache) {}
        val remounted = TurnActionHost(client, cache = shared.snapshotCache) {}
        val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
        val anchor = TurnActionAnchor(TURN, "input-b")
        val earlier = first.cache.begin(SESSION, anchor)
        val latest = remounted.cache.begin(SESSION, anchor)
        val fresh = TurnActionSnapshot(input("input-b"))
        assertTrue(remounted.cache.finish(SESSION, anchor, latest, fresh, signal))
        assertFalse(first.cache.finish(SESSION, anchor, earlier, TurnActionSnapshot(input("stale")), signal))
        assertFalse(first.cache.isCurrent(SESSION, anchor, earlier))
        assertSame(fresh, first.cache.peek(SESSION, anchor, signal, null))
        for (other in listOf(TurnActionAnchor(TURN), TurnActionAnchor(TURN, "input-a"), TurnActionAnchor(messageId = "input-b"))) {
            assertNull(remounted.cache.peek(SESSION, other, null, null))
        }
        assertNull(remounted.cache.peek("other-session", anchor, null, null))
    }

    @Test fun legacyConfirmationWithOnlyMessageIdRestoresAndRechecksTheSameExactMessage() {
        val signal = TurnActionRefreshSignal(false, "head", 0, 1L)
        val anchor = TurnActionAnchor(messageId = "old-input")
        val wire = input("old-input")
        val calls = mutableListOf<String>()
        val client = TurnActionClient { method, path, payload ->
            calls += "$method $path"
            if (method == "GET") wire else {
                val sent = requireNotNull(payload)
                assertFalse(sent.has("turnId"))
                assertEquals("old-input", sent.getString("messageId"))
                JSONObject().put("operationId", sent.getString("operationId")).put("rolledBack", true)
            }
        }
        val original = confirmation(anchor, wire, signal)
        assertEquals(anchor, original.anchor)
        assertNotNull(client.submitConfirmed(original, { signal }, { true }))
        assertEquals(listOf("GET $PATH?messageId=old-input", "POST $PATH"), calls)
    }

    private fun row(id: String, role: String, turnId: String? = TURN) = JSONObject()
        .put("id", id).put("role", role).put("turnId", turnId).put("text", "body").put("status", "final")

    private fun history(vararg rows: JSONObject) = PocketModels.buildMapFromMessages(SESSION, rows.toList())

    private fun gateway(revision: Int) = JSONObject().put("app", "agent-pocket-gateway")
        .put("version", "0.1.0-coordination.$revision")

    private fun ambiguous(vararg ids: String): JSONObject {
        val values = org.json.JSONArray(ids.map { JSONObject().put("turnId", TURN).put("messageId", it) })
        return JSONObject().put("selection", JSONObject().put("status", "ambiguous").put("candidates", values))
    }

    private fun input(id: String, text: String = "Original input") = JSONObject("""{"expectedTurnId":"guard-for-head",
        "turnActions":{"rollbackTurn":{"supported":true,"available":true,"mode":"native"}},
        "rollbackPreview":{"fileChanges":[{"path":"original.txt","action":"modify"}]}}""")
        .put("input", JSONObject().put("messageId", id).put("text", text))

    private fun confirmation(
        anchor: TurnActionAnchor, wire: JSONObject, signal: TurnActionRefreshSignal, source: String? = null
    ): TurnActionConfirmation {
        val choice = anchor.putInto(JSONObject().put("session", SESSION).put("action", "rollbackTurn")
            .put("op", "original-operation").put("snapshot", wire))
        if (source != null) choice.put("source", JSONObject().put("messageId", source).put("role", "assistant"))
        return TurnActionConfirmation(choice.toString(), signal)
    }

    @Test fun multiInputWholeTurnSnapshotParsesTurnInputsBindsUserBubbleAndWarnsAboveTwo() {
        val turnId = "01a23ef9-13eb-7d31-b5c8-c8fbea146109"
        val map = PocketModels.buildMapFromMessages(
            SESSION,
            listOf(
                JSONObject("""{"id":"msg_u1","role":"user","turnId":"$turnId","text":"主输入"}"""),
                JSONObject("""{"id":"msg_u2","role":"user","turnId":"$turnId","text":"追问二"}"""),
                JSONObject("""{"id":"msg_u3","role":"user","turnId":"$turnId","text":"追问三"}"""),
                JSONObject("""{"id":"msg_a1","role":"assistant","turnId":"$turnId","text":"回复"}""")
            )
        )
        val snap = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"$turnId","turnActions":{
            "retryTurn":{"supported":true,"available":false,"reason":"多输入轮次请使用「编辑重发」","mode":"queue"},
            "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"},
            "rollbackTurn":{"supported":true,"available":true,"mode":"native"}},
            "rollbackPreview":{"userInputCount":3,"removedStepCount":9,"fileChanges":[]},
            "input":{"messageId":"native_u1","text":"主输入"},
            "turnInputs":[
                {"index":1,"messageId":"native_u1","text":"主输入","plain":true},
                {"index":2,"messageId":"native_u2","text":"追问二","plain":true},
                {"index":3,"messageId":"native_u3","text":"追问三","plain":true}
            ]}"""))

        assertEquals(3, snap.userInputCount)
        assertEquals(3, snap.turnInputs.size)
        assertTrue(snap.bindsSource(TurnActionAnchor(turnId = turnId), TurnActionSource("msg_u3", "user"), SESSION, map))
        assertTrue(snap.bindsSource(TurnActionAnchor(turnId = turnId), TurnActionSource("msg_a1", "assistant"), SESSION, map))
        assertTrue(snap.requiresMultiInputLossWarning(TurnAction.rollbackTurn, revertOriginal = true))
        assertTrue(snap.requiresMultiInputLossWarning(TurnAction.editAndResend, revertOriginal = true))
        assertFalse(snap.requiresMultiInputLossWarning(TurnAction.editAndResend, revertOriginal = false))

        val twoInputSnap = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"$turnId","turnActions":{
            "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"},
            "rollbackTurn":{"supported":true,"available":true,"mode":"native"}},
            "rollbackPreview":{"userInputCount":2}}"""))
        assertFalse(twoInputSnap.requiresMultiInputLossWarning(TurnAction.rollbackTurn, revertOriginal = true))
        assertFalse(twoInputSnap.requiresMultiInputLossWarning(TurnAction.editAndResend, revertOriginal = true))
    }

    @Test fun appendOnlyEditAndResendStaysEditableDuringLiveStreamingAndUsesPreflightExpectedTurnId() {
        fun signal(
            running: Boolean = false,
            currentTurnId: String = "head-1",
            queuedCount: Int = 0,
            chatLoadedNonce: Long = 1L,
            hasCancelableQueued: Boolean = false,
            writable: Boolean = true,
            capabilities: Set<String> = setOf("turnActions"),
            platformAgent: String = "antigravity",
            chatOpenNonce: Long = 3L,
            turnWriteRevision: Long = 2L,
            rowTurnId: String = TURN
        ) = TurnActionRefreshSignal(
            running = running,
            currentTurnId = currentTurnId,
            queuedCount = queuedCount,
            chatLoadedNonce = chatLoadedNonce,
            hasCancelableQueued = hasCancelableQueued,
            writable = writable,
            capabilities = capabilities,
            online = true,
            platformAgent = platformAgent,
            chatOpenNonce = chatOpenNonce,
            turnWriteRevision = turnWriteRevision
        ).apply {
            history = history(row("input-a", "user", rowTurnId).put("text", "Original input"))
        }

        fun editWire(expectedTurnId: String, mode: String = "queue") = JSONObject("""{"expectedTurnId":"$expectedTurnId",
            "turnActions":{"editAndResend":{"supported":true,"available":true,"mode":"$mode"},
            "rollbackTurn":{"supported":true,"available":${mode == "revertAndResend"},"mode":"native"}},
            "input":{"messageId":"input-a","text":"Original input"}}""")

        val anchor = TurnActionAnchor(turnId = TURN)
        val initial = signal()
        val choice = anchor.putInto(
            JSONObject().put("session", SESSION).put("action", "editAndResend")
                .put("op", "op-stream-append").put("snapshot", editWire("head-1", mode = "queue"))
                .put("source", JSONObject().put("messageId", "input-a").put("role", "user"))
        ).toString()
        val confirmation = TurnActionConfirmation(choice, initial)
        assertFalse(confirmation.willRevertNow)

        // Live streaming ticks must NOT expire an append-only edit while the user is typing.
        val streaming = signal(
            running = true,
            currentTurnId = "head-2",
            queuedCount = 2,
            chatLoadedNonce = 9L,
            hasCancelableQueued = true
        )
        confirmation.expireIfOutdated(streaming)
        assertFalse(confirmation.expired)
        assertTrue(confirmation.allowsSubmission(streaming))
        confirmation.edited = "Revised while streaming"

        val posts = mutableListOf<JSONObject>()
        val client = TurnActionClient { method, path, body ->
            when {
                path == HEALTH -> gateway(176)
                method == "GET" -> editWire("head-2", mode = "queue")
                else -> {
                    val sent = requireNotNull(body)
                    posts += sent
                    JSONObject().put("operationId", sent.getString("operationId")).put("sessionId", SESSION)
                        .put("operation", JSONObject().put("operationId", "ta-stream-append")
                            .put("sessionId", SESSION).put("receiptState", "queued"))
                }
            }
        }

        val receipt = requireNotNull(client.submitConfirmed(confirmation, { streaming }, { true }))
        confirmation.recordReceipt(receipt)
        assertEquals(TurnActionReceiptState.ACCEPTED, receipt.state)
        assertNotNull(confirmation.settledResult)
        val sent = posts.single()
        assertEquals("head-2", sent.getString("expectedTurnId"))
        assertEquals("Revised while streaming", sent.getString("text"))
        assertFalse(sent.getBoolean("revert"))

        // Genuine authority changes MUST still expire append-only editAndResend.
        val revocations = listOf(
            signal(writable = false),
            signal(chatOpenNonce = 4L),
            signal(turnWriteRevision = 3L),
            signal(capabilities = emptySet()),
            signal(platformAgent = "codex"),
            signal(rowTurnId = "rebound-turn")
        )
        for (revoked in revocations) {
            val fresh = TurnActionConfirmation(choice, initial)
            fresh.expireIfOutdated(revoked)
            assertTrue("Expected append edit to expire on authority change: $revoked", fresh.expired)
            assertFalse(fresh.allowsSubmission(revoked))
        }
    }

    @Test fun rollbackAndRevertingEditStillStrictlyExpireOnStreamingOrPlanDrift() {
        val initial = TurnActionRefreshSignal(
            running = false, currentTurnId = "head-1", queuedCount = 0, chatLoadedNonce = 1L,
            capabilities = setOf("turnActions"), platformAgent = "antigravity"
        )
        val streamingDrifts = listOf(
            initial.copy(running = true),
            initial.copy(currentTurnId = "head-2"),
            initial.copy(queuedCount = 1),
            initial.copy(chatLoadedNonce = 2L),
            initial.copy(hasCancelableQueued = true)
        )
        val revertWire = JSONObject("""{"expectedTurnId":"head-1",
            "turnActions":{"rollbackTurn":{"supported":true,"available":true,"mode":"native"},
                "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"}},
            "rollbackPreview":{"removedStepCount":2,"fileChanges":[{"path":"App.kt","action":"modify"}]},
            "input":{"messageId":"input-a","text":"Original input"}}""")

        fun makeConfirmation(action: TurnAction, op: String) = TurnActionConfirmation(
            TurnActionAnchor(TURN).putInto(
                JSONObject().put("session", SESSION).put("action", action.name)
                    .put("op", op).put("snapshot", revertWire)
            ).toString(),
            initial
        )

        for (action in listOf(TurnAction.rollbackTurn, TurnAction.editAndResend)) {
            for (drifted in streamingDrifts) {
                val conf = makeConfirmation(action, "op-strict-${action.name}")
                assertTrue(conf.willRevertNow)
                conf.expireIfOutdated(drifted)
                assertTrue("$action with willRevertNow=true must expire on $drifted", conf.expired)
                assertFalse(conf.allowsSubmission(drifted))
            }
        }

        // Preflight expectedTurnId or rollbackPreview drift must still reject reverting editAndResend.
        for (changedWire in listOf(
            JSONObject(revertWire.toString()).put("expectedTurnId", "head-2"),
            JSONObject(revertWire.toString()).put(
                "rollbackPreview",
                JSONObject("""{"removedStepCount":3,"fileChanges":[{"path":"Other.kt","action":"modify"}]}""")
            )
        )) {
            val conf = makeConfirmation(TurnAction.editAndResend, "op-revert-drift")
            conf.edited = "New text"
            val client = TurnActionClient { method, path, _ ->
                assertEquals("GET", method)
                if (path == HEALTH) gateway(176) else changedWire
            }
            assertNull(client.submitConfirmed(conf, { initial }, { true }))
            assertTrue(conf.expired)
            assertTrue(conf.rollbackPlanChanged)
            assertFalse(conf.hasAttempt)
        }

        // Toggling revertOriginal off during streaming keeps it editable, and toggling back on expires immediately.
        val toggled = makeConfirmation(TurnAction.editAndResend, "op-toggle-back")
        toggled.revertOriginal = false
        val drifted = initial.copy(running = true, currentTurnId = "head-2")
        toggled.expireIfOutdated(drifted)
        assertFalse(toggled.expired)
        toggled.revertOriginal = true
        toggled.expireIfOutdated(drifted)
        assertTrue(toggled.expired)
        assertFalse(toggled.allowsSubmission(drifted))
    }

    private companion object {
        const val SESSION = "codex:s99"
        const val TURN = "native 99/step"
        const val PATH = "/api/agents/sessions/codex%3As99/turn-actions"
        const val HEALTH = "/api/health?readonly=1"
    }
}
