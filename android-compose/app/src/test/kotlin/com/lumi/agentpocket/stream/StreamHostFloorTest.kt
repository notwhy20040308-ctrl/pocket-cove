package com.lumi.agentpocket

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StreamHostFloorTest {
    @Test fun legacyFoldKeepsFinalReplyAndMapsProcessAnchors() {
        val turns = listOf(question(), progress(), reply())
        val projection = SemanticStreamEngine.frame(turns, null, away = false, active = false).displayed
        assertEquals(listOf("question", "reply"), projection.visibleTurns.map { it.id })
        assertEquals("reply", projection.hierarchy.finalReplyOf("question"))
        assertEquals("reply", projection.visibleAnchorId("progress", emptySet()))
        assertEquals("progress", projection.visibleAnchorId("progress", setOf("question")))
        assertEquals(turns, projection.visibleTurns(setOf("question")))
        assertEquals(listOf("progress"), projection.processEntries("reply").map { it.id })
    }

    @Test fun completedTurnCannotFoldReceiptsOrPendingApprovalIntoItsFinalReply() {
        val receiptStates = listOf("sending", "pending", "queued", "accepted", "failed", "rejected", "uncertain")
        val receipts = receiptStates.map { status ->
            turn("receipt-$status", "user", status).apply { operationId = "op-$status" }
        }
        val approval = turn("approval", "assistant", "final").apply {
            raw = JSONObject("""{"meta":{"approval":"pending","phase":"commentary"}}""")
        }
        val resolved = turn("resolved", "assistant", "final", "commentary").apply {
            meta.put("approval", "approved")
        }
        val turns = listOf(question(), progress()) + receipts + listOf(approval, resolved, reply())
        val projection = SemanticStreamEngine.frame(turns, null, away = false, active = false).displayed
        assertEquals(listOf("question") + receipts.map { it.id } + listOf("approval", "resolved", "reply"),
            projection.visibleTurns.map { it.id })
        assertEquals(StreamHostNotice.APPROVAL, approval.hostNotice())
        assertEquals(resolved.id, projection.visibleAnchorId(resolved.id, emptySet()))
        for (receipt in receipts) {
            assertEquals(StreamHostNotice.DELIVERY, receipt.hostNotice())
            assertEquals(receipt.id, projection.visibleAnchorId(receipt.id, emptySet()))
            assertEquals(receipt.operationId, projection.visibleTurns.single { it.id == receipt.id }.operationId)
        }
        assertEquals("approval", projection.visibleAnchorId("approval", emptySet()))
        assertEquals(turns, projection.visibleTurns(setOf("question")))
    }

    @Test fun metadataOnlyApprovalUpdateRemainsVisibleDuringReadingFreeze() {
        val question = question()
        val old = progress()
        val pending = progress().apply { meta.put("approval", "pending") }
        val tail = turn("tail", "assistant", "streaming", "final_answer")
        val frame = SemanticStreamEngine.frame(
            listOf(question, pending, tail), listOf(question, old, tail), away = true, active = true
        )
        val shown = frame.displayed.visibleTurns.single { it.id == pending.id }
        assertSame(pending, shown)
        assertEquals(StreamHostNotice.APPROVAL, shown.hostNotice())
    }

    @Test fun frozenReadPositionKeepsStreamingTextWhileHostUsesLiveTurnAndReceipts() {
        val question = question()
        val tail = turn("reply", "assistant", "streaming", "final_answer").apply { fullText = "First paragraph" }
        val updated = reply().apply { fullText = "First paragraph\n\nNew text" }
        val receipt = turn("next", "user", "queued").apply { operationId = "next-op" }
        val live = listOf(question, updated, receipt)
        val frame = SemanticStreamEngine.frame(live, listOf(question, tail), away = true, active = false)

        assertTrue(frame.hiddenUpdates)
        assertEquals(tail.fullText, frame.displayed.visibleTurns.single { it.id == tail.id }.fullText)
        assertEquals("next-op", frame.displayed.visibleTurns.single { it.id == receipt.id }.operationId)
        assertEquals("reply", frame.live.hierarchy.finalReplyOf(question.id))
        assertEquals("next-op", frame.live.visibleTurns.last().operationId)
        assertEquals(StreamHostNotice.DELIVERY, frame.live.visibleTurns.last().hostNotice())
        assertFalse(SemanticStreamEngine.shouldFollow(detailOpen = false, away = true, scrolling = false))
        assertFalse(SemanticStreamEngine.shouldFollow(detailOpen = true, away = false, scrolling = false))
        assertFalse(SemanticStreamEngine.shouldFollow(detailOpen = false, away = false, scrolling = true))
        assertTrue(SemanticStreamEngine.shouldFollow(detailOpen = false, away = false, scrolling = false))

        val resumed = SemanticStreamEngine.frame(live, listOf(question, tail), away = false, active = false)
        assertFalse(resumed.hiddenUpdates)
        assertEquals(live, resumed.displayed.visibleTurns)
    }

    @Test fun canOpenChatProcessOnlyAllowsEligibleTurnsInActiveSession() {
        val map = PocketModels.ConversationMapData().apply {
            sessionId = "fixture:floor"
            turns.addAll(listOf(question(), reply(), turn("pending", "assistant", "streaming"),
                turn("delivery-failed", "assistant", "final")))
        }
        for (message in listOf("question", "pending", "delivery-failed", "stale")) {
            assertFalse(message, canOpenChatProcess(map.sessionId, map, message))
        }
        assertFalse(canOpenChatProcess("fixture:other", map, "reply"))
        assertTrue(canOpenChatProcess(map.sessionId, map, "reply"))
    }

    @Test fun turnUpdateInvalidatesCachedRollbackPermissionAndUsesTheFreshHostTurnId() {
        val session = PocketModels.SessionItem().apply {
            id = "fixture:floor"
            status = "idle"
        }
        val running = AgentPocketUiState(activeSession = session, chatStatus = "running", currentTurnId = "running-turn")
        fun signal(state: AgentPocketUiState) = state.chatProjection().let {
            it.turnActionRefreshSignal(requireNotNull(it.activeSession))
        }
        val finished = running.copy(chatStatus = "idle", currentTurnId = "finished-turn")
        val reads = mutableListOf<String>()
        val client = TurnActionClient { method, path, _ ->
            assertEquals("GET", method)
            reads.add(path)
            if (reads.size == 1) JSONObject("""
                {"expectedTurnId":"running-turn","input":{"messageId":"question","text":"Original input"},"turnActions":{"rollbackTurn":{
                    "supported":true,"available":false,"reason":"Finish the active turn first"}}}
            """.trimIndent()) else JSONObject("""
                {"expectedTurnId":"finished-turn","input":{"messageId":"question","text":"Original input"},"turnActions":{"rollbackTurn":{
                    "supported":true,"available":true}}}
            """.trimIndent())
        }
        val action = TurnAction.rollbackTurn
        val host = TurnActionHost(client) { fail("Reading capabilities selected a mutation") }
        val pending = client.read(session.id, "question")
        host.rememberSnapshot(session.id, "question", pending, signal(running))
        assertSame(pending, host.peek(session.id, "question", signal(running)))
        assertEquals("Finish the active turn first", pending.reasonOf(action))
        assertThrows(IllegalArgumentException::class.java) { pending.request(action, "op-1", "question", "") }
        assertNull(host.peek(session.id, "question", signal(finished)))

        val ready = client.read(session.id, "question")
        host.rememberSnapshot(session.id, "question", ready, signal(finished))
        assertSame(ready, host.peek(session.id, "question", signal(finished)))
        val refreshed = finished.copy(chatLoadedNonce = finished.chatLoadedNonce + 1)
        assertNull(host.peek(session.id, "question", signal(refreshed)))
        assertTrue(reads.all { it.endsWith("/turn-actions?messageId=question") })
        val request = ready.request(action, "op-2", "question", "", confirmFileRevert = true)
        assertEquals("finished-turn", request.getString("expectedTurnId"))
        assertEquals("op-2", request.getString("operationId"))
        assertEquals("question", request.getString("messageId"))
        assertTrue(request.getBoolean("confirmFileRevert"))
    }

    @Test fun cachedLabelsCannotAuthorizeWhileReopeningOrAfterReadFailure() {
        val cached = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"head","turnActions":{
            "rollbackTurn":{"supported":true,"available":true}}}"""))
        val action = TurnAction.rollbackTurn
        val reopened = TurnActionRead(cached)
        assertSame(cached, reopened.display)
        assertTrue(reopened.waiting)
        assertNull(reopened.selectable(action))

        reopened.fail("Fixture reread failed")
        assertSame(cached, reopened.display)
        assertEquals("Fixture reread failed", reopened.error)
        assertNull(reopened.selectable(action))

        val retried = TurnActionRead(cached)
        retried.complete(cached)
        assertSame(cached, retried.selectable(action))
        retried.invalidate()
        retried.complete(cached)
        assertNull(retried.selectable(action))
    }

    @Test fun sameTurnRefreshKeyTracksWriteabilityCapabilitiesAndConnection() {
        val session = PocketModels.SessionItem().apply { id = "fixture:floor"; writable = true }
        val connected = PocketModels.ConnectionMeta().apply { online = true }
        val offline = PocketModels.ConnectionMeta().apply { online = false }
        val state = AgentPocketUiState(activeSession = session, currentTurnId = "head", connMeta = connected)
        fun signal(input: AgentPocketUiState) = input.chatProjection().let {
            it.turnActionRefreshSignal(requireNotNull(it.activeSession))
        }
        val key = signal(state)
        session.writable = false
        assertEquals(key.copy(writable = false), signal(state))
        session.writable = true
        session.capabilities.add("turnActions")
        assertEquals(key.copy(capabilities = key.capabilities + "turnActions"), signal(state))
        session.capabilities.remove("turnActions")
        assertEquals(key.copy(online = false), signal(state.copy(connMeta = offline)))
    }

    @Test fun staleSelectionAndStartedResendCannotPostAfterObservedRevocation() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L, capabilities = setOf("turnActions"))
        var live: TurnActionRefreshSignal? = key
        val selections = mutableListOf<TurnActionConfirmation>()
        val host = TurnActionHost(TurnActionClient { _, _, _ -> error("No transport during selection") }, { live }) {
            selections.add(it)
        }
        val snapshot = JSONObject("""{"expectedTurnId":"head","input":{"messageId":"question","text":"Original input"},"turnActions":{
            "retryTurn":{"supported":true,"available":true,"mode":"queue"},
            "rollbackTurn":{"supported":true,"available":true}}}""")
        fun selection(action: TurnAction) = JSONObject()
            .put("session", "fixture:floor").put("messageId", "question")
            .put("action", action.name).put("op", "op-${action.name}").put("snapshot", snapshot)
            .toString()

        live = key.copy(writable = false)
        assertFalse(host.select(selection(TurnAction.rollbackTurn), key))
        live = key
        assertTrue(host.select(selection(TurnAction.rollbackTurn), key))
        val pending = selections.single()
        live = key.copy(capabilities = emptySet())
        assertNull(pending.requestForSubmission(live, pending.snapshot))
        assertNull(pending.requestForSubmission(key, pending.snapshot))
        assertNull(pending.body)

        live = key
        assertTrue(host.select(selection(TurnAction.retryTurn), key))
        val waiting = selections.last()
        assertNull(waiting.requestForSubmission(key.copy(online = false), waiting.snapshot))
        assertNull(waiting.body)

        assertTrue(host.select(selection(TurnAction.retryTurn), key))
        val submitted = selections.last()
        val request = requireNotNull(submitted.requestForSubmission(key, submitted.snapshot)).body
        assertFalse(request.getBoolean("revert"))
        assertEquals("op-retryTurn", request.getString("operationId"))

        assertNull(submitted.requestForSubmission(key.copy(writable = false), submitted.snapshot))
        submitted.recordReceipt(TurnActionReceipt(TurnActionReceiptState.MISSING))
        assertNull(submitted.requestForSubmission(key, submitted.snapshot))
        assertEquals(request.toString(), submitted.body)
    }

    @Test fun disconnectedAndReadOnlyScopesKeepKnownSupportUntilTheServerRemovesIt() {
        val host = TurnActionHost(TurnActionClient { _, _, _ -> error("Cache rendering must not use transport") }) {}
        val key = TurnActionRefreshSignal(false, "head", 0, 1L, capabilities = setOf("turnActions"))
        val session = "fixture:floor"
        val reply = "user-message"
        val action = TurnAction.rollbackTurn
        val supported = TurnActionSnapshot(JSONObject("""{"expectedTurnId":"head","turnActions":{
            "rollbackTurn":{"supported":true,"available":true}}}"""))
        host.rememberSnapshot(session, null, supported, key)
        host.rememberSnapshot(session, reply, supported, key)

        val disconnected = key.copy(online = false)
        val readOnly = key.copy(writable = false, capabilities = emptySet())
        assertEquals(TurnActionAccessBlock.OFFLINE, disconnected.accessBlock)
        assertEquals(TurnActionAccessBlock.READ_ONLY, readOnly.accessBlock)
        assertNull(host.peek(session, null, disconnected))
        assertNull(host.peek(session, reply, readOnly))
        assertNull(host.peek("different-session", null))
        for (message in listOf(null, reply)) {
            val read = TurnActionRead(host.peek(session, message))
            assertEquals(listOf(action), read.display?.supported?.map { it.action })
            assertNull(read.selectable(action))

            val withdrawn = TurnActionSnapshot(JSONObject("""{"turnActions":{
                "rollbackTurn":{"supported":false,"available":false}}}"""))
            read.complete(withdrawn)
            host.rememberSnapshot(session, message, withdrawn, key)
            assertTrue(TurnActionRead(host.peek(session, message)).display!!.supported.isEmpty())
        }
    }

    @Test fun observedFilePlanChangeBlocksBothFirstPostAndRetryOfTheOriginalBody() {
        val session = "fixture:floor"
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        for (action in listOf(TurnAction.rollbackTurn, TurnAction.retryTurn, TurnAction.editAndResend)) {
            var file = "A.kt"
            var reads = 0
            val attempts = mutableListOf<String>()
            val executed = linkedMapOf<String, String>()
            var receiptReads = 0
            val client = TurnActionClient { method, target, body ->
                when (method) {
                    "GET" -> {
                        if (target == "/api/operations/review-b") {
                            receiptReads += 1
                            throw missingTurnReceipt()
                        }
                        assertTrue(target.endsWith("/turn-actions?messageId=question"))
                        reads += 1
                        JSONObject("""{"expectedTurnId":"head","turnActions":{
                            "rollbackTurn":{"supported":true,"available":true,"mode":"native"},
                            "retryTurn":{"supported":true,"available":true,"mode":"revertAndResend"},
                            "editAndResend":{"supported":true,"available":true,"mode":"revertAndResend"}},
                            "rollbackPreview":{"removedStepCount":1,"fileChanges":[
                                {"fileUri":"file:///workspace/$file","path":"$file","action":"modify"}]},
                            "input":{"messageId":"question","text":"Original"}}""")
                    }
                    "POST" -> {
                        val request = requireNotNull(body)
                        assertEquals("head", request.getString("expectedTurnId"))
                        assertTrue(request.getBoolean("confirmFileRevert"))
                        assertEquals(action.name, request.getString("action"))
                        if (action != TurnAction.rollbackTurn) assertTrue(request.getBoolean("revert"))
                        attempts.add(request.toString())
                        executed.putIfAbsent(request.getString("operationId"), file)
                        throw java.io.IOException("Fixture reply was lost after execution")
                    }
                    else -> error(method)
                }
            }
            fun select(op: String): TurnActionConfirmation {
                val shown = client.read(session, "question")
                return TurnActionConfirmation(JSONObject()
                    .put("session", session).put("messageId", "question").put("op", op)
                    .put("action", action.name).put("snapshot", shown.data).toString(), key)
            }

            val stale = select("review-a")
            assertEquals("A.kt", stale.snapshot.fileChanges.single().path)
            file = "B.kt"
            assertNull(client.submitConfirmed(stale, { key }, { true }))
            assertTrue(stale.rollbackPlanChanged)
            assertNull(stale.body)
            assertTrue(attempts.isEmpty())
            assertEquals(2, reads)

            val reconfirmed = select("review-b")
            assertEquals("B.kt", reconfirmed.snapshot.fileChanges.single().path)
            assertThrows(java.io.IOException::class.java) { client.submitConfirmed(reconfirmed, { key }, { true }) }
            assertEquals(mapOf("review-b" to "B.kt"), executed)
            assertEquals(4, reads)

            reconfirmed.recordReceipt(client.lookupReceipt(reconfirmed))
            file = "C.kt"
            assertNull(client.submitConfirmed(reconfirmed, { key }, { true }))
            assertEquals(2, receiptReads)
            assertEquals(5, reads)
            assertEquals(1, attempts.size)
            assertTrue(reconfirmed.rollbackPlanChanged)
            assertEquals(mapOf("review-b" to "B.kt"), executed)
        }
    }

    @Test fun resultUnknownCanOnlyRetryExplicitlyWithSameBodyAfterTwoMissingReceiptChecks() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        var live = key
        val attempts = mutableListOf<String>()
        var receiptReads = 0
        var accepted = false
        val op = "original-id"
        val confirmation = queueConfirmation(op, key)
        val client = TurnActionClient { method, target, body ->
            if (method == "GET") {
                if (target.endsWith("/turn-actions?messageId=question")) return@TurnActionClient confirmation.snapshot.data
                assertEquals("/api/operations/$op", target)
                receiptReads += 1
                if (!accepted) throw missingTurnReceipt()
                JSONObject().put("operationId", op).put("receiptState", "accepted")
            } else {
                val posted = requireNotNull(body)
                assertEquals(op, posted.getString("operationId"))
                assertFalse(posted.getBoolean("revert"))
                attempts.add(posted.toString())
                if (attempts.size == 1) throw java.io.IOException("Fixture response lost")
                JSONObject().put("operationId", op).put("sessionId", confirmation.sessionId)
                    .put("operation", deliveryReceipt(confirmation, "queued"))
            }
        }

        assertThrows(java.io.IOException::class.java) { client.submitConfirmed(confirmation, { live }, { true }) }
        assertEquals(1, attempts.size)
        assertNull(client.submitConfirmed(confirmation, { live }, { true }))
        assertEquals(0, receiptReads)

        live = key.copy(online = false)
        assertNull(client.submitConfirmed(confirmation, { live }, { true }))
        live = key
        confirmation.recordReceipt(client.lookupReceipt(confirmation))
        assertEquals(TurnActionReceiptState.MISSING, confirmation.receipt?.state)
        assertEquals(1, attempts.size)
        assertEquals(TurnActionReceiptState.ACCEPTED, client.submitConfirmed(confirmation, { live }, { true })?.state)
        assertEquals(2, receiptReads)
        assertEquals(2, attempts.size)
        assertEquals(attempts.first(), attempts.last())

        // A receipt that has been observed cannot become retryable after a later 404.
        accepted = true
        confirmation.recordReceipt(client.lookupReceipt(confirmation))
        accepted = false
        confirmation.recordReceipt(client.lookupReceipt(confirmation))
        assertEquals(TurnActionReceiptState.ACCEPTED, confirmation.receipt?.state)
        assertNull(client.submitConfirmed(confirmation, { live }, { true }))
        assertEquals(2, attempts.size)
    }

    @Test fun missingReceiptCannotReplayAChangedQueuedInput() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val confirmation = queueConfirmation("queued-input-changed", key)
        val steps = mutableListOf<String>()
        var transportStarted = false
        val client = TurnActionClient { method, target, _ ->
            when {
                method == "POST" -> {
                    steps.add("send")
                    transportStarted = true
                    throw java.io.IOException("Fixture response lost")
                }
                target.startsWith("/api/operations/") -> {
                    steps.add("receipt")
                    throw missingTurnReceipt()
                }
                else -> {
                    steps.add("read target")
                    if (transportStarted) JSONObject(confirmation.snapshot.data.toString())
                        .put("input", JSONObject().put("messageId", "question").put("text", "Changed input"))
                    else confirmation.snapshot.data
                }
            }
        }

        assertThrows(java.io.IOException::class.java) { client.submitConfirmed(confirmation, { key }, { true }) }
        confirmation.recordReceipt(client.lookupReceipt(confirmation))
        assertNull(client.submitConfirmed(confirmation, { key }, { true }))
        assertTrue(confirmation.expired)
        assertEquals(listOf("read target", "send", "receipt", "receipt", "read target"), steps)
    }

    @Test fun gatewayRevocationExpiresOldConfirmationBeforeProjectionChanges() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        for ((status, code) in listOf(403 to "FORBIDDEN", 409 to "SESSION_READ_ONLY", 409 to "TURN_ACTION_UNAVAILABLE")) {
            val confirmation = queueConfirmation("observed-revocation", key)
            val methods = mutableListOf<String>()
            val client = TurnActionClient { method, path, _ ->
                methods.add(method)
                if (method == "POST") throw PocketHttp.ApiError(status, JSONObject().put("code", code))
                if (path.startsWith("/api/operations/")) throw missingTurnReceipt()
                confirmation.snapshot.data
            }
            assertThrows(PocketHttp.ApiError::class.java) { client.submitConfirmed(confirmation, { key }, { true }) }
            assertTrue(confirmation.expired)
            assertTrue(confirmation.needsReceipt)
            confirmation.recordReceipt(client.lookupReceipt(confirmation))
            assertFalse(confirmation.needsReceipt)
            assertNull(client.submitConfirmed(confirmation, { key }, { true }))
            assertEquals(listOf("GET", "POST", "GET"), methods)
        }
    }

    @Test fun filePreviewReadCannotOutlivePermissionRevocation() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        var live = key
        val snapshot = JSONObject("""{"expectedTurnId":"head","turnActions":{
            "rollbackTurn":{"supported":true,"available":true,"mode":"native"}}}""")
        val confirmation = TurnActionConfirmation(JSONObject()
            .put("session", "fixture:floor").put("messageId", "question")
            .put("action", "rollbackTurn").put("op", "original-rollback")
            .put("snapshot", snapshot).toString(), key)
        val transport = mutableListOf<String>()
        val client = TurnActionClient { method, _, _ ->
            transport.add(method)
            live = key.copy(writable = false)
            snapshot
        }
        assertNull(client.submitConfirmed(confirmation, { live }, { true }))
        assertEquals(listOf("GET"), transport)
        assertFalse(confirmation.hasAttempt)
        live = key
        assertNull(client.submitConfirmed(confirmation, { live }, { true }))
        assertEquals(listOf("GET"), transport)
    }

    @Test fun leavingDiscardsDraftsAndBlocksAPreflightThatAlreadyStarted() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val state = TurnActionConfirmationState()
        val draft = queueConfirmation("draft", key)
        state.select(draft)
        assertTrue(requireNotNull(draft.work).claim())

        state.onLeaveSession()
        assertTrue(state.hidden)
        assertNull(state.current)
        assertFalse(draft.hasAttempt)
        assertNull(draft.requestForSubmission(key, draft.snapshot))

        val fresh = queueConfirmation("chosen-after-return", key)
        state.select(fresh)
        assertSame(fresh, state.current)
        assertFalse(state.hidden)
        assertNotNull(fresh.requestForSubmission(key, fresh.snapshot))
    }

    @Test fun leavingDuringPostRetainsAcceptedReceiptAndOriginalBodyUntilResolved() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L, capabilities = setOf("turnActions"))
        val state = TurnActionConfirmationState()
        val original = queueConfirmation("sent-before-leaving", key)
        state.select(original)
        val sends = mutableListOf<String>()
        val receiptReads = mutableListOf<String>()
        val client = TurnActionClient { method, path, body ->
            when {
                method == "POST" -> {
                    sends.add(requireNotNull(body).toString())
                    state.onLeaveSession()
                    JSONObject().put("operationId", original.operationId)
                        .put("operation", deliveryReceipt(original, "queued"))
                }
                path.startsWith("/api/operations/") -> {
                    receiptReads.add(path)
                    JSONObject().put("operationId", original.operationId).put("receiptState", "completed")
                        .put("result", JSONObject().put("operation", deliveryReceipt(original, "completed")))
                }
                else -> original.snapshot.data
            }
        }
        val response = client.submitConfirmed(original, { key }, { true })
        assertTrue(state.hidden)
        assertTrue(original.receiptOnly)
        assertSame(original, state.current)
        assertEquals(TurnActionReceiptState.UNKNOWN, original.receipt?.state)
        assertTrue(state.blocksSelection)
        state.select(queueConfirmation("blocked-while-unknown", key))
        assertSame(original, state.current)
        assertFalse(state.hidden)
        state.dismiss(original)
        assertTrue(state.hidden)

        original.recordReceipt(requireNotNull(response))
        assertEquals(TurnActionReceiptState.ACCEPTED, original.receipt?.state)
        assertNull(original.result)
        assertNotNull(original.settledResult)
        assertFalse(state.blocksSelection)

        state.reopen()
        assertFalse(state.hidden)
        original.recordReceipt(client.lookupReceipt(original))
        assertEquals("completed", original.result?.getJSONObject("operation")?.getString("receiptState"))
        assertEquals(sends.single(), original.body)
        assertEquals(listOf("/api/operations/${original.operationId}"), receiptReads)
        assertNull(client.submitConfirmed(original, { key }, { true }))
        assertEquals(1, sends.size)

        state.dismiss(original)
        assertNull(state.current)
    }

    @Test fun acceptedEditAndResendSettlesCleanlyAndAllowsImmediateSecondEditableDialog() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L, capabilities = setOf("turnActions"))
        for ((mode, wireState, expectedState) in listOf(
            Triple("queue", "queued", TurnActionReceiptState.ACCEPTED),
            Triple("revertAndResend", "accepted", TurnActionReceiptState.ACCEPTED),
            Triple("queue", "running", TurnActionReceiptState.EXECUTING)
        )) {
            val state = TurnActionConfirmationState()
            val first = editConfirmation("op-edit-1-$mode-$wireState", key, mode)
            first.edited = "First revised text"
            state.select(first)
            val client = TurnActionClient { method, _, body ->
                if (method == "POST") {
                    JSONObject().put("operationId", requireNotNull(body).getString("operationId"))
                        .put("sessionId", first.sessionId)
                        .put("operation", deliveryReceipt(first, wireState))
                } else first.snapshot.data
            }

            val receipt = requireNotNull(client.submitConfirmed(first, { key }, { true }))
            first.recordReceipt(receipt)
            assertEquals(expectedState, first.receipt?.state)
            assertNull(first.result)
            assertNotNull(first.settledResult)
            assertFalse(state.blocksSelection)

            state.dismiss(first)
            assertNull(state.current)
            assertFalse(state.hidden)

            val second = editConfirmation("op-edit-2-$mode-$wireState", key, mode)
            state.select(second)
            assertSame(second, state.current)
            assertNull(second.body)
            assertFalse(second.expired)
            assertTrue(second.allowsSubmission(key))
        }

        // Non-resend actions (rollbackTurn) must NOT settle on ACCEPTED.
        val rollbackState = TurnActionConfirmationState()
        val rollback = turnConfirmation(TurnAction.rollbackTurn, "op-rb-accepted", key, "native")
        rollbackState.select(rollback)
        val attempt = requireNotNull(rollback.requestForSubmission(key, rollback.snapshot))
        rollback.finishSubmission(attempt, notAdmitted = false)
        rollback.recordReceipt(TurnActionReceipt(TurnActionReceiptState.ACCEPTED))
        assertNull(rollback.settledResult)
        assertTrue(rollbackState.blocksSelection)
        rollbackState.dismiss(rollback)
        assertSame(rollback, rollbackState.current)
        assertTrue(rollbackState.hidden)
    }

    @Test fun discardClearsUncertainAttemptOnlyWhenNotBusy() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L, capabilities = setOf("turnActions"))
        val state = TurnActionConfirmationState()
        val dropped = editConfirmation("op-dropped", key, "queue")
        dropped.edited = "Edited text"
        state.select(dropped)
        val client = TurnActionClient { method, _, _ ->
            if (method == "POST") throw java.io.IOException("Connection dropped mid-POST")
            dropped.snapshot.data
        }
        assertThrows(java.io.IOException::class.java) { client.submitConfirmed(dropped, { key }, { true }) }
        assertEquals(TurnActionReceiptState.UNKNOWN, dropped.receipt?.state)
        assertTrue(state.blocksSelection)
        state.dismiss(dropped)
        assertTrue(state.hidden)
        assertSame(dropped, state.current)

        val blocked = editConfirmation("op-blocked", key, "queue")
        state.select(blocked)
        assertSame(dropped, state.current)
        assertFalse(state.hidden)

        // Busy guard: discard must not clear while a receipt check is running.
        dropped.schedule(TurnActionWorkKind.CHECK_RECEIPT, key)
        val checkWork = requireNotNull(dropped.work)
        assertTrue(dropped.busy)
        state.discard(dropped)
        assertSame(dropped, state.current)

        dropped.finishWork(checkWork)
        assertFalse(dropped.busy)
        state.discard(dropped)
        assertNull(state.current)
        assertFalse(state.hidden)
        assertFalse(state.blocksSelection)

        val fresh = editConfirmation("op-fresh", key, "queue")
        state.select(fresh)
        assertSame(fresh, state.current)
        assertNull(fresh.body)
        assertTrue(fresh.allowsSubmission(key))
    }

    @Test fun expiredMissingReceiptStaysAvailableAfterLeaveUntilExplicitlyClosedWhenNeverForwarded() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val state = TurnActionConfirmationState()
        val original = queueConfirmation("outcome-to-check", key)
        state.select(original)
        val attempt = requireNotNull(original.requestForSubmission(key, original.snapshot))
        original.finishSubmission(attempt, notAdmitted = true)
        original.recordReceipt(TurnActionReceipt(TurnActionReceiptState.MISSING))

        state.onLeaveSession()
        assertTrue(state.hidden)
        assertTrue(original.hasAttempt)
        assertFalse(original.needsReceipt)
        assertSame(original, state.current)
        assertFalse(original.allowsSubmission(key))
        state.select(queueConfirmation("premature", key))
        assertSame(original, state.current)
        state.dismiss(original)
        assertNull(state.current)
    }

    @Test fun missingReceiptAfterAPossibleWriteStaysAvailableAndBlocksAReplacement() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val state = TurnActionConfirmationState()
        val original = queueConfirmation("possibly-sent", key)
        state.select(original)
        val attempt = requireNotNull(original.requestForSubmission(key, original.snapshot))
        original.finishSubmission(attempt, notAdmitted = false)
        state.onLeaveSession()
        original.recordReceipt(TurnActionReceipt(TurnActionReceiptState.MISSING))
        state.reopen()
        assertTrue(original.needsReceipt)
        assertFalse(original.canReselectAfterMissing)
        state.dismiss(original)
        state.select(queueConfirmation("replacement", key))
        assertSame(original, state.current)
    }

    @Test fun postAndLookupUseTheSameDeliveryWireStateTable() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val expected = mapOf(
            TurnActionReceiptState.ACCEPTED to listOf("accepted", "queued", "sending"),
            TurnActionReceiptState.EXECUTING to listOf("applied", "running"),
            TurnActionReceiptState.COMPLETED to listOf("completed"),
            TurnActionReceiptState.REJECTED to listOf("rejected", "cancelled", "skipped", "failed", "error"),
            TurnActionReceiptState.UNKNOWN to listOf("", "uncertain", "unknown", "terminal", "future_state")
        )
        for ((state, wireValues) in expected) for (wire in wireValues) {
            val confirmation = queueConfirmation("wire-table", key)
            val sent = mutableListOf<String>()
            val client = TurnActionClient { method, path, body ->
                sent.add("$method $path")
                val leaf = deliveryReceipt(confirmation, wire)
                if (method == "POST") {
                    assertEquals(confirmation.operationId, body?.getString("operationId"))
                    assertFalse(requireNotNull(body).getBoolean("revert"))
                    JSONObject("""{"ok":true,"sessionId":"fixture:floor","operationId":"wire-table"}""")
                        .put("operation", leaf)
                } else if (path.startsWith("/api/operations/")) {
                    JSONObject("""{"ok":true,"operationId":"wire-table","sessionId":"fixture:floor",
                        "receiptState":"applied"}""")
                        .put("result", JSONObject().put("sessionId", confirmation.sessionId).put("operation", leaf))
                } else confirmation.snapshot.data
            }
            val post = requireNotNull(client.submitConfirmed(confirmation, { key }, { true }))
            val lookup = client.lookupReceipt(confirmation)
            assertEquals("POST wire value: $wire", state, post.state)
            assertEquals("GET wire value: $wire", state, lookup.state)
            assertEquals(state == TurnActionReceiptState.COMPLETED, lookup.result != null)
            assertEquals(listOf("GET /api/agents/sessions/fixture%3Afloor/turn-actions?messageId=question",
                "POST /api/agents/sessions/fixture%3Afloor/turn-actions", "GET /api/operations/wire-table"), sent)
        }
    }

    @Test fun deliveryProgressSurvivesStaleSnapshotsAndSettlesOnlyOnTheMatchingTerminalReceipt() {
        for (terminal in listOf("completed", "rejected")) {
            val key = TurnActionRefreshSignal(false, "head", 0, 1L)
            val confirmation = queueConfirmation("original-turn-op", key)
            var getReply = JSONObject()
            var getFailure: Exception? = null
            var posts = 0
            val client = TurnActionClient { method, path, _ ->
                if (method == "POST") {
                    posts++
                    JSONObject().put("operationId", confirmation.operationId)
                        .put("sessionId", confirmation.sessionId)
                        .put("operation", deliveryReceipt(confirmation, "queued"))
                } else if (path.startsWith("/api/operations/")) {
                    assertEquals("/api/operations/${confirmation.operationId}", path)
                    getFailure?.let { throw it }
                    getReply
                } else confirmation.snapshot.data
            }
            confirmation.recordReceipt(requireNotNull(client.submitConfirmed(confirmation, { key }, { true })))
            assertEquals(TurnActionReceiptState.ACCEPTED, confirmation.receipt?.state)
            assertTrue(confirmation.needsReceipt)

            fun lookup(
                outer: String, child: JSONObject? = null, parentId: String = confirmation.operationId,
                session: String = confirmation.sessionId
            ) {
                getReply = JSONObject().put("operationId", parentId).put("sessionId", session)
                    .put("receiptState", outer)
                    .put("result", JSONObject().put("sessionId", confirmation.sessionId).put("operation", child))
                confirmation.recordReceipt(client.lookupReceipt(confirmation))
            }

            lookup("completed")
            assertEquals(TurnActionReceiptState.ACCEPTED, confirmation.receipt?.state)
            assertNull(confirmation.result)

            for (late in listOf("applied", "queued", "applied", "terminal", "uncertain")) {
                lookup("applied", deliveryReceipt(confirmation, late))
                assertEquals(late, TurnActionReceiptState.EXECUTING, confirmation.receipt?.state)
                assertTrue(confirmation.needsReceipt)
                assertNull(confirmation.result)
                assertFalse(confirmation.allowsSubmission(key))
            }
            assertThrows(java.io.IOException::class.java) {
                lookup("completed", deliveryReceipt(confirmation, "completed"), parentId = "other-parent")
            }
            assertThrows(java.io.IOException::class.java) {
                lookup("completed", deliveryReceipt(confirmation, "completed"), session = "fixture:other")
            }
            assertThrows(java.io.IOException::class.java) {
                lookup("completed", deliveryReceipt(confirmation, "completed").put("sessionId", "fixture:other"))
            }
            assertThrows(java.io.IOException::class.java) {
                lookup("completed", deliveryReceipt(confirmation, "completed").put("operationId", "other-child"))
            }
            getFailure = java.io.IOException("Fixture timeout")
            assertThrows(java.io.IOException::class.java) { client.lookupReceipt(confirmation) }
            getFailure = missingTurnReceipt()
            confirmation.recordReceipt(client.lookupReceipt(confirmation))
            getFailure = null
            assertEquals(TurnActionReceiptState.EXECUTING, confirmation.receipt?.state)

            val child = deliveryReceipt(confirmation, terminal).put("message", "Native turn failed")
            lookup("applied", child)
            val expected = if (terminal == "completed") TurnActionReceiptState.COMPLETED else TurnActionReceiptState.REJECTED
            lookup("queued", deliveryReceipt(confirmation, "queued"))
            lookup("completed", deliveryReceipt(confirmation, if (terminal == "completed") "rejected" else "completed"))
            assertEquals(expected, confirmation.receipt?.state)
            assertEquals(terminal == "completed", confirmation.result != null)
            assertFalse(confirmation.needsReceipt)
            if (terminal == "rejected") assertEquals("Native turn failed", confirmation.receipt?.reason)
            assertNull(client.submitConfirmed(confirmation, { key }, { true }))
            assertEquals(1, posts)
        }
    }

    @Test fun checkedWireRequiresAnActualOutcomeForSynchronousAndDeliveryOperations() {
        val key = TurnActionRefreshSignal(false, "head", 0, 1L)
        val rollback = turnConfirmation(TurnAction.rollbackTurn, "rollback", key, "native")
        val reset = turnConfirmation(TurnAction.resetSession, "reset", key, "native")
        val resend = queueConfirmation("resend", key)
        val replacement = JSONObject("""{"session":{"id":"fixture:new-session"}}""")
        val rolledBack = JSONObject("""{"sessionId":"fixture:floor","rolledBack":true}""")
        for ((confirmation, data) in listOf(rollback to rolledBack, reset to replacement)) {
            val client = TurnActionClient { method, path, _ ->
                when {
                    method == "POST" -> JSONObject(data.toString()).put("operationId", confirmation.operationId)
                    path.startsWith("/api/operations/") ->
                        JSONObject().put("operationId", confirmation.operationId).put("receiptState", "completed").put("result", data)
                    else -> confirmation.snapshot.data
                }
            }
            assertEquals(TurnActionReceiptState.COMPLETED, client.submitConfirmed(confirmation, { key }, { true })?.state)
            assertEquals(TurnActionReceiptState.COMPLETED, client.lookupReceipt(confirmation).state)
        }
        fun read(confirmation: TurnActionConfirmation, json: JSONObject): TurnActionReceipt {
            json.put("operationId", confirmation.operationId)
            return TurnActionClient { _, _, _ -> json }.lookupReceipt(confirmation)
        }
        val envelope = JSONObject("""{"receiptState":"completed","result":{}}""")
        assertEquals(TurnActionReceiptState.UNKNOWN, read(rollback, envelope).state)
        assertEquals(TurnActionReceiptState.UNKNOWN, read(reset, envelope).state)
        assertEquals(TurnActionReceiptState.ACCEPTED, read(resend, envelope).state)
        val invalidPost = TurnActionClient { method, _, _ ->
            if (method == "GET") resend.snapshot.data
            else JSONObject().put("operationId", "different-parent")
                .put("operation", deliveryReceipt(resend, "completed"))
        }
        assertThrows(java.io.IOException::class.java) { invalidPost.submitConfirmed(resend, { key }, { true }) }
        assertEquals(TurnActionReceiptState.UNKNOWN, resend.receipt?.state)
        assertFalse(resend.allowsSubmission(key))
        val failure = JSONObject("""{"receiptState":"rejected","message":"Write was rejected before delivery"}""")
        assertEquals(TurnActionReceiptState.REJECTED, read(resend, failure).state)
        val child = deliveryReceipt(resend, "completed").put("turnOutcome", "error")
        val candidate = JSONObject("""{"receiptState":"completed"}""")
            .put("result", JSONObject().put("operation", child))
        assertEquals(TurnActionReceiptState.REJECTED, read(resend, candidate).state)
        candidate.getJSONObject("result").put("deliveryOperationId", "unrelated-checkpoint")
        assertThrows(java.io.IOException::class.java) { read(resend, candidate) }
    }

    private fun deliveryReceipt(confirmation: TurnActionConfirmation, wireState: String) = JSONObject()
        .put("operationId", "ta-child-${confirmation.operationId}")
        .put("sessionId", confirmation.sessionId)
        .put("receiptState", wireState)

    private fun turnConfirmation(action: TurnAction, op: String, key: TurnActionRefreshSignal, mode: String) =
        TurnActionConfirmation(
            JSONObject().put("session", "fixture:floor")
                .put("action", action.name).put("op", op)
                .put("snapshot", JSONObject("""{"expectedTurnId":"head","turnActions":{
                    "${action.name}":{"supported":true,"available":true,"mode":"$mode"}}}"""))
                .toString(), key
        )

    private fun queueConfirmation(op: String, key: TurnActionRefreshSignal) = TurnActionConfirmation(
        JSONObject().put("session", "fixture:floor").put("messageId", "question")
            .put("action", "retryTurn").put("op", op)
            .put("snapshot", JSONObject("""{"expectedTurnId":"head","input":{"messageId":"question","text":"Original input"},
                "turnActions":{"retryTurn":{"supported":true,"available":true,"mode":"queue"}}}"""))
            .toString(), key
    )

    private fun editConfirmation(op: String, key: TurnActionRefreshSignal, mode: String) = TurnActionConfirmation(
        JSONObject().put("session", "fixture:floor").put("messageId", "question")
            .put("action", "editAndResend").put("op", op)
            .put("snapshot", JSONObject("""{"expectedTurnId":"head","input":{"messageId":"question","text":"Original input"},
                "turnActions":{"editAndResend":{"supported":true,"available":true,"mode":"$mode"},
                "rollbackTurn":{"supported":true,"available":${mode == "revertAndResend"},"mode":"native"}}}"""))
            .toString(), key
    )

    private fun missingTurnReceipt() =
        PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))

    @Test fun rollbackPlanComparesNativeFileIdentityAndCurrentAuthorization() {
        fun plan(uri: String, steps: Int = 2, available: Boolean = true) = TurnActionSnapshot(JSONObject("""
            {"expectedTurnId":"head","turnActions":{"rollbackTurn":{
                "supported":true,"available":$available,"mode":"native"}},
             "rollbackPreview":{"removedStepCount":$steps,"fileChanges":[
                {"path":"main.kt","fileUri":"$uri","action":"modify"}]}}
        """.trimIndent()))
        val first = plan("file:///first/src/main.kt")
        assertTrue(first.matchesRollbackPlan(plan("file:///first/src/main.kt"), TurnAction.rollbackTurn))
        assertFalse(first.matchesRollbackPlan(plan("file:///second/src/main.kt"), TurnAction.rollbackTurn))
        assertFalse(first.matchesRollbackPlan(plan("file:///first/src/main.kt", steps = 3), TurnAction.rollbackTurn))
        assertFalse(first.matchesRollbackPlan(plan("file:///first/src/main.kt", available = false), TurnAction.rollbackTurn))
    }

    @Test fun queueOnlyResendsStayAppendOnlyWhenSameTurnGainsRollbackBeforePost() {
        val sessionId = "fixture:floor"
        val sameTurn = "turn-head"
        val key = TurnActionRefreshSignal(false, sameTurn, 0, 1)
        val posted = mutableListOf<JSONObject>()
        val client = TurnActionClient { method, _, body ->
            if (method == "GET") {
                JSONObject("""{"expectedTurnId":"$sameTurn","input":{"messageId":"question","text":"Original input"},"turnActions":{
                    "retryTurn":{"supported":true,"available":true,"mode":"queue"},
                    "editAndResend":{"supported":true,"available":true,"mode":"queue"}}}""")
            } else {
                // The executor now finds rollback available on the same turn. A missing flag authorizes it.
                val request = requireNotNull(body)
                posted.add(request)
                JSONObject().put("operationId", request.getString("operationId"))
                    .put("rolledBack", !request.has("revert") || request.getBoolean("revert"))
                    .put("operation", JSONObject().put("operationId", "ta-append")
                        .put("sessionId", sessionId).put("receiptState", "queued"))
            }
        }

        val initial = client.read(sessionId, "question")
        for (action in listOf(TurnAction.retryTurn, TurnAction.editAndResend)) {
            val confirmation = TurnActionConfirmation(JSONObject()
                .put("session", sessionId)
                .put("action", action.name)
                .put("op", "op-${action.name}")
                .put("messageId", "question")
                .put("snapshot", initial.data)
                .toString(), key)
            assertEquals(action == TurnAction.retryTurn, confirmation.sending)
            confirmation.edited = "edited input"
            val request = confirmation.request()
            assertTrue(request.has("revert"))
            assertFalse(request.getBoolean("revert"))
            assertEquals(sameTurn, request.getString("expectedTurnId"))
            assertFalse(request.has("confirmFileRevert"))
            assertEquals(TurnActionReceiptState.ACCEPTED, client.submitConfirmed(confirmation, { key }, { true })?.state)
            confirmation.edited = "different draft after retry"
            assertEquals(request.toString(), confirmation.request().toString())
        }
        assertEquals(listOf("op-retryTurn", "op-editAndResend"), posted.map { it.getString("operationId") })

        // The older direct edit path also requests append even if its read sees native rollback.
        initial.data.getJSONObject("turnActions").getJSONObject("editAndResend").put("mode", "revertAndResend")
        val newer = TurnActionSnapshot(initial.data)
        assertTrue(newer.isRevertAndResend(TurnAction.editAndResend))
        assertFalse(newer.request(TurnAction.editAndResend, "legacy-edit", "question", "edited").getBoolean("revert"))
    }

    @Test fun inspectorResolvesLiveReceiptByOperationAndRejectsStaleOrAmbiguousIdentity() {
        val sid = "fixture:floor"
        val receipt = turn("local-receipt", "user", "queued").apply { operationId = "queued-op" }
        val selection = requireNotNull(TurnInspectorSelection.from(sid, receipt))
        val failed = turn("server-message", "user", "failed").apply { operationId = receipt.operationId }
        val sibling = turn("sibling", "user", "queued").apply { operationId = "another-op" }
        fun map(owner: String, vararg nodes: PocketModels.TurnNode) =
            PocketModels.ConversationMapData().apply { sessionId = owner; turns.addAll(nodes) }

        assertSame(receipt, selection.resolve(sid, map(sid, receipt, sibling)))
        assertSame(failed, selection.resolve(sid, map(sid, failed, sibling)))
        assertNull(selection.resolve("fixture:other", map(sid, failed)))
        assertNull(selection.resolve(sid, map("fixture:other", failed)))
        assertNull(selection.resolve(sid, map(sid, sibling)))
        assertNull(selection.resolve(sid, map(sid, receipt, failed)))

        val reply = turn("reply-id", "assistant", "final")
        val replySelection = requireNotNull(TurnInspectorSelection.from(sid, reply))
        val refreshed = turn(reply.id, "assistant", "final").apply { fullText = "New content" }
        assertSame(refreshed, replySelection.resolve(sid, map(sid, refreshed)))
    }

    @Test fun handoffRestoresReadAnchorAndCaretWhileLiveDraftAndReceiptsStayOwnedByHost() {
        val session = PocketModels.SessionItem().apply { id = "fixture:floor" }
        val draft = WorkbenchModels.SessionDraft(sessionId = session.id, text = "next draft", revision = 4)
        val queued = turn("queued", "user", "queued").apply { operationId = "queued-op" }
        val map = PocketModels.ConversationMapData().apply { turns.add(queued) }
        val state = AgentPocketUiState(activeSession = session, activeDraft = draft, mapData = map,
            sendingOperations = mapOf(session.id to "sending-op"))
        val anchor = ReadingAnchor("question", listOf("reply", "question"), ParagraphKey("Before", 0),
            paragraphOffset = 12, messageOffset = 22, following = false)
        val original = ChatContinuity().apply {
            captureReading = { anchor }
            processTurn.value = "reply"
            edit(TextFieldValue(draft.text, TextRange(2, 4)), draft) { fail("Moving the selection changed the draft") }
        }
        val snap = original.handoff(state, settingsOpen = false)
        assertEquals(mapOf("sending-op" to "sending", "queued-op" to "queued"), snap.operations)

        val replacement = ChatContinuity()
        replacement.restore(snap, "fixture:other", draft)
        assertNull(replacement.reading)
        assertNull(replacement.processTurn.value)
        replacement.restore(snap, session.id, draft)
        assertEquals(anchor, replacement.reading)
        assertEquals("reply", replacement.processTurn.value)
        assertEquals(TextFieldValue(draft.text, TextRange(2, 4)), replacement.editorValue(draft))

        val newer = draft.copy(text = "updated while switching", revision = 5)
        replacement.restore(snap, session.id, newer)
        assertEquals(TextFieldValue(newer.text, TextRange(newer.text.length)), replacement.editorValue(newer))
        val settled = state.copy(activeDraft = newer, sendingOperations = emptyMap(),
            mapData = PocketModels.ConversationMapData())
        assertTrue(replacement.handoff(settled, settingsOpen = false).operations.isEmpty())
    }

    private fun question() = turn("question", "user", "final")
    private fun progress() = turn("progress", "assistant", "final", "commentary")
    private fun reply() = turn("reply", "assistant", "final", "final_answer")

    private fun turn(messageId: String, speaker: String, wireStatus: String, phase: String? = null) =
        PocketModels.TurnNode().apply {
            id = messageId
            role = speaker
            status = wireStatus
            fullText = messageId
            operationId = ""
            if (phase != null) meta = JSONObject().put("phase", phase)
        }
}
