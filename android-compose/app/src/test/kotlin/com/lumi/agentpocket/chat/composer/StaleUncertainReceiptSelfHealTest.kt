package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StaleUncertainReceiptSelfHealTest {

    // Mirrors PocketStore.pendingOperations SQL filter:
    // WHERE state IN ('sending','accepted','queued','applied','uncertain','failed')
    private val pocketStorePendingStates = setOf("sending", "accepted", "queued", "applied", "uncertain", "failed")

    private inner class InMemoryReceiptHarness(
        val sid: String = "antigravity:7242",
        initialPendingOp: JSONObject? = null,
        initialMessages: List<JSONObject> = emptyList(),
        initialDraft: WorkbenchModels.SessionDraft = WorkbenchModels.SessionDraft(sessionId = "antigravity:7242"),
        initialQueued: List<QueuedOperationItem> = emptyList()
    ) {
        val operationsTbl = LinkedHashMap<String, Pair<String, JSONObject>>()
        val activeMessages = initialMessages.toMutableList()
        var draft: WorkbenchModels.SessionDraft = initialDraft
        var queuedOperations: List<QueuedOperationItem> = initialQueued
        var persistedCacheCount: Int = 0
        var restoredAttachmentsCount: Int = 0
        var steerConflict: String? = "previous conflict"

        init {
            if (initialPendingOp != null) {
                val opId = initialPendingOp.getString("operationId")
                val st = initialPendingOp.optString("receiptState", initialPendingOp.optString("status", "uncertain"))
                operationsTbl[opId] = st to initialPendingOp
            }
        }

        fun pendingOperations(): List<JSONObject> = operationsTbl.values
            .filter { (st, _) -> st in pocketStorePendingStates }
            .map { (_, payload) -> JSONObject(payload.toString()) }

        fun applyReceipt(opId: String, receipt: JSONObject?, chatStatus: String = "idle", background: Boolean = false): PolledReceiptOutcome {
            val pending = pendingOperations().firstOrNull { it.optString("operationId") == opId }
            return applyOperationReceiptOutcome(
                sid = sid,
                operationId = opId,
                receipt = receipt,
                pending = pending,
                chatStatus = chatStatus,
                background = background,
                skipMessageIdPrefix = "",
                upsertOperation = { id, _, st, payload ->
                    operationsTbl[id] = st to JSONObject(payload.toString())
                },
                reconcileSendResponse = { id, _, realId, rState, serverRef, optimistic, chatStatusAtSend ->
                    val outcome = SessionPendingReconciler.reconcileSendResponseInMemory(
                        messages = activeMessages,
                        queuedOperations = queuedOperations,
                        opId = id,
                        realId = realId,
                        rState = rState,
                        serverRef = serverRef,
                        optimistic = optimistic,
                        chatStatusAtSend = chatStatusAtSend,
                        sigOf = ::toMessageSig
                    )
                    operationsTbl[id] = outcome.persistedState to JSONObject(optimistic.toString())
                    queuedOperations = outcome.queuedOperations
                    outcome.movedToQueuedTray
                },
                removeLocalOptimisticOperation = { id, _ ->
                    val before = activeMessages.size
                    activeMessages.removeAll { m ->
                        val mid = m.optString("id", "")
                        m.optString("operationId") == id &&
                            (mid.startsWith("local-") || mid.startsWith("pending-"))
                    }
                    activeMessages.size != before
                },
                updateOperationMessage = { id, _, _, mutate ->
                    activeMessages.firstOrNull { it.optString("operationId") == id }?.let(mutate)
                },
                persistActiveMessagesCache = { _ ->
                    persistedCacheCount++
                },
                settleDraft = { _, id, effectiveState ->
                    draft = WorkbenchModels.reconcileSubmittedDraft(draft, id, effectiveState)
                },
                restoreSubmittedAttachments = { _, payload ->
                    val atts = payload.optJSONArray("attachments")
                    if (atts != null && atts.length() > 0) {
                        restoredAttachmentsCount += atts.length()
                    }
                },
                releaseMissingReceipt = { _, id ->
                    val row = pendingOperations().firstOrNull { it.optString("operationId") == id }
                    if (row != null) {
                        row.put("receiptState", "rejected")
                            .put("status", "rejected")
                            .put("reasonCode", "OPERATION_NOT_FOUND")
                        operationsTbl[id] = "rejected" to row
                    }
                    val unlocked = SessionSendController.unlockMissingDraft(draft, id, null)
                    if (unlocked != null) {
                        draft = unlocked
                        if (row != null) {
                            val atts = row.optJSONArray("attachments")
                            if (atts != null && atts.length() > 0) restoredAttachmentsCount += atts.length()
                        }
                    }
                    val before = activeMessages.size
                    activeMessages.removeAll { m ->
                        val mid = m.optString("id", "")
                        m.optString("operationId") == id &&
                            (mid.startsWith("local-") || mid.startsWith("pending-"))
                    }
                    val removed = activeMessages.size != before
                    if (removed) persistedCacheCount++
                    val prevQueuedSize = queuedOperations.size
                    queuedOperations = QueuedOperationsLogic.removeQueuedItem(queuedOperations, id)
                    unlocked != null || row != null || removed || queuedOperations.size != prevQueuedSize
                },
                updateUiState = { _, effectiveState, _, _, _, _, _, _, _, _, _, _, _ ->
                    if (effectiveState in TERMINAL_RECEIPT_STATES) {
                        queuedOperations = QueuedOperationsLogic.removeQueuedItem(queuedOperations, opId)
                    }
                    if (effectiveState in setOf("accepted", "queued", "applied", "completed")) {
                        steerConflict = null
                    }
                }
            )
        }
    }

    private fun localUncertainOp(
        opId: String = "op-p37i",
        ref: String = "P-37I",
        text: String = "21小时前发的消息",
        withAttachment: Boolean = false
    ): JSONObject = JSONObject().apply {
        put("id", "local-$opId")
        put("operationId", opId)
        put("reference", ref)
        put("role", "user")
        put("text", text)
        put("status", "uncertain")
        put("receiptState", "uncertain")
        if (withAttachment) {
            put("attachments", JSONArray().put(JSONObject().put("id", "att-1").put("name", "shot.png")))
        }
    }

    private fun serverPendingStub(
        opId: String = "op-srv-only",
        ref: String = "P-38A",
        text: String = "服务端占位消息"
    ): JSONObject = JSONObject().apply {
        put("id", "pending-$opId")
        put("operationId", opId)
        put("reference", ref)
        put("role", "user")
        put("text", text)
        put("status", "uncertain")
        put("receiptState", "uncertain")
    }

    @Test
    fun switchedChatSettlesOriginalDraftAndLedgerWithoutUpdatingOpenConversation() {
        val sid = "codex:original"
        val opId = "op-p37i"
        val visible = localUncertainOp(text = "current conversation")
        val harness = InMemoryReceiptHarness(
            sid = sid,
            initialPendingOp = localUncertainOp(),
            initialMessages = listOf(visible),
            initialDraft = WorkbenchModels.SessionDraft(sid, text = "sent", revision = 2L,
                pendingOperationId = opId, pendingSubmitRevision = 2L),
        )
        val receipt = JSONObject().put("operationId", opId).put("sessionId", sid)
            .put("receiptState", "completed").put("messageId", "remote")
        val outcome = harness.applyReceipt(opId, receipt, background = true)
        assertTrue(outcome.isTerminal)
        assertEquals("completed", harness.operationsTbl.getValue(opId).first)
        assertTrue(harness.pendingOperations().isEmpty())
        assertNull(harness.draft.pendingOperationId)
        assertEquals("current conversation", harness.activeMessages.single().getString("text"))
        assertEquals("uncertain", visible.getString("status"))
        assertEquals(0, harness.persistedCacheCount)
        assertEquals("previous conflict", harness.steerConflict)
    }

    @Test
    fun backgroundProbeLeavesOriginalPendingWhenEvidenceIsMissingOrBelongsElsewhere() {
        val harness = InMemoryReceiptHarness(initialPendingOp = localUncertainOp().put("receiptGatewayId", "work"))
        val id = "op-p37i"
        for (receipt in listOf(
            null,
            JSONObject().put("state", "completed"),
            JSONObject().put("operationId", id).put("sessionId", "codex:elsewhere").put("state", "completed"),
            JSONObject().put("operationId", "another").put("sessionId", harness.sid).put("state", "completed"),
            JSONObject().put("operationId", id).put("sessionId", harness.sid).put("state", "completed").put("gatewayId", "other"),
            JSONObject().put("operationId", id).put("sessionId", "elsewhere").put("operation",
                JSONObject().put("operationId", id).put("sessionId", harness.sid).put("state", "completed")),
        )) {
            assertFalse(harness.applyReceipt(id, receipt, background = true).handled)
            assertEquals("uncertain", harness.pendingOperations().single().getString("receiptState"))
        }
    }

    @Test
    fun changingActiveComputerKeepsOriginalReceiptOwnerButRebindingDoesNot() {
        val owner = ReceiptOwner("desk", "gw-work")
        val original = HostEntry("desk", "PC", gatewayId = "gw-work")
        val home = HostEntry("home", "PC", gatewayId = "gw-home")
        assertTrue(owner.stillBound(HostIndex("home", listOf(home, original))))
        assertFalse(owner.stillBound(HostIndex("home", listOf(home))))
        assertFalse(owner.stillBound(HostIndex("home", listOf(home, original.copy(gatewayId = "replacement")))))
    }

    @Test
    fun classifyMissingUncertainReceiptTriggersProbePastGraceAndRespectsSafetyGuards() {
        val t0 = 1_796_800_000_000L
        val twentyOneHoursLater = t0 + 21L * 3600L * 1000L

        // Exact P-3A2 scenario: P-37I from 21h ago is absent from authoritative pendingOperations=[]
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-p37i",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 10_000L,
                nowMs = twentyOneHoursLater,
                opReference = "P-37I"
            )
        )
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-p37i",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-37I",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                isActivelySending = false,
                nowMs = twentyOneHoursLater
            )
        )

        // Fresh receipted uncertain op within 15s grace -> WAIT_GRACE (no premature probe/deletion)
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.WAIT_GRACE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-fresh",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-NEW",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                isActivelySending = false,
                nowMs = t0 + 5_000L
            )
        )

        // Still listed in server pendingOperations -> NONE
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.NONE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-active",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-ACT",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = setOf("op-active"),
                isActivelySending = false,
                nowMs = twentyOneHoursLater
            )
        )

        // Truncated or non-authoritative pending list, actively sending, or no server reference -> NONE
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.NONE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-p37i",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-37I",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = true,
                serverPendingOpIds = emptySet(),
                isActivelySending = false,
                nowMs = twentyOneHoursLater
            )
        )
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.NONE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-p37i",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-37I",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = false,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                isActivelySending = false,
                nowMs = twentyOneHoursLater
            )
        )
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.NONE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-p37i",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "P-37I",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                isActivelySending = true,
                nowMs = twentyOneHoursLater
            )
        )
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.NONE,
            MessageReconcile.classifyMissingUncertainReceipt(
                opId = "op-no-ref",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opReference = "",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                isActivelySending = false,
                nowMs = twentyOneHoursLater
            )
        )

        // Locked draft absent from authoritative pendingOperations past grace -> PROBE_RECEIPT
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.PROBE_RECEIPT,
            MessageReconcile.classifyLockedDraftMissingPending(
                pendingOperationId = "op-p37i",
                draftUpdatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                activeSendingOpId = null,
                nowMs = twentyOneHoursLater
            )
        )
        assertEquals(
            MessageReconcile.StaleUncertainReceiptAction.WAIT_GRACE,
            MessageReconcile.classifyLockedDraftMissingPending(
                pendingOperationId = "op-p37i",
                draftUpdatedAtMs = t0,
                hasAuthoritativePendingList = true,
                pendingListTruncated = false,
                serverPendingOpIds = emptySet(),
                activeSendingOpId = null,
                nowMs = t0 + 4_000L
            )
        )
    }

    @Test
    fun staleReceiptedUncertainOpHealsCompletelyAcrossAllAbortedTerminalStatesAnd404() {
        val abortedStates = listOf("rejected", "failed", "cancelled", "canceled", "skipped", "expired", "withdrawn")
        for (serverState in abortedStates) {
            val opId = "op-$serverState"
            val opRow = localUncertainOp(opId = opId, ref = "P-37I", text = "待发内容", withAttachment = true)
            val lockedDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "待发内容",
                revision = 9L,
                pendingSubmitRevision = 9L,
                pendingOperationId = opId
            )
            val harness = InMemoryReceiptHarness(
                initialPendingOp = opRow,
                initialMessages = listOf(JSONObject(opRow.toString())),
                initialDraft = lockedDraft,
                initialQueued = listOf(QueuedOperationItem(operationId = opId, reference = "P-37I", receiptState = "uncertain"))
            )
            val receipt = JSONObject()
                .put("sessionId", harness.sid)
                .put("operation", JSONObject().put("operationId", opId).put("state", serverState).put("reference", "P-37I"))

            val outcome = harness.applyReceipt(opId, receipt)
            assertTrue("Expected handled for $serverState", outcome.handled)
            assertTrue("Expected terminal for $serverState", outcome.isTerminal)
            assertTrue("operations_tbl must retire $serverState from pendingOperations()", harness.pendingOperations().isEmpty())
            assertTrue("local-$opId bubble must be removed for $serverState", harness.activeMessages.isEmpty())
            assertEquals("Cache must be persisted after bubble removal for $serverState", 1, harness.persistedCacheCount)
            assertTrue("queuedOperations must remove $serverState", harness.queuedOperations.isEmpty())
            assertNull("Draft lock must unlock for $serverState", harness.draft.pendingOperationId)
            assertNull("Draft submit revision must clear for $serverState", harness.draft.pendingSubmitRevision)
            assertEquals("Draft text must be preserved for $serverState", "待发内容", harness.draft.text)
            assertEquals("Attachments must be restored for $serverState", 1, harness.restoredAttachmentsCount)
        }

        // HTTP 404 OPERATION_NOT_FOUND -> receipt == null
        val op404 = "op-missing-404"
        val opRow404 = localUncertainOp(opId = op404, ref = "P-404", text = "被清理的旧消息", withAttachment = true)
        val harness404 = InMemoryReceiptHarness(
            initialPendingOp = opRow404,
            initialMessages = listOf(JSONObject(opRow404.toString())),
            initialDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "被清理的旧消息",
                revision = 3L,
                pendingSubmitRevision = 3L,
                pendingOperationId = op404
            ),
            initialQueued = listOf(QueuedOperationItem(operationId = op404, reference = "P-404", receiptState = "uncertain"))
        )
        val outcome404 = harness404.applyReceipt(op404, receipt = null)
        assertTrue(outcome404.handled)
        assertTrue(outcome404.isTerminal)
        assertTrue(outcome404.isMissingReceipt)
        assertTrue(outcome404.releasedMissing)
        assertTrue("404 must retire operations_tbl row", harness404.pendingOperations().isEmpty())
        assertTrue("404 must remove stale local bubble", harness404.activeMessages.isEmpty())
        assertEquals(1, harness404.persistedCacheCount)
        assertTrue(harness404.queuedOperations.isEmpty())
        assertNull(harness404.draft.pendingOperationId)
        assertEquals("被清理的旧消息", harness404.draft.text)
        assertEquals(1, harness404.restoredAttachmentsCount)
    }

    @Test
    fun staleUncertainOpHealsWhenServerReportsCompletedWithOrWithoutPendingRow() {
        // Case 1: pending != null, server reports completed without messageId -> retires row, removes stale bubble, clears unedited draft
        val opId = "op-done-1"
        val opRow = localUncertainOp(opId = opId, ref = "P-DONE", text = "已完成消息")
        val harness = InMemoryReceiptHarness(
            initialPendingOp = opRow,
            initialMessages = listOf(JSONObject(opRow.toString())),
            initialDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "已完成消息",
                revision = 4L,
                pendingSubmitRevision = 4L,
                pendingOperationId = opId
            ),
            initialQueued = listOf(QueuedOperationItem(operationId = opId, reference = "P-DONE", receiptState = "uncertain"))
        )
        val completedReceipt = JSONObject()
            .put("sessionId", harness.sid)
            .put("operation", JSONObject().put("operationId", opId).put("state", "completed").put("reference", "P-DONE"))

        val outcome = harness.applyReceipt(opId, completedReceipt)
        assertTrue(outcome.handled)
        assertTrue(outcome.isTerminal)
        assertTrue(harness.pendingOperations().isEmpty())
        assertTrue(harness.activeMessages.isEmpty())
        assertEquals(1, harness.persistedCacheCount)
        assertTrue(harness.queuedOperations.isEmpty())
        assertNull(harness.draft.pendingOperationId)
        assertEquals("", harness.draft.text)
        assertNull(harness.steerConflict)

        // Case 2: pending == null (server-only pending-$opId stub), server reports completed -> removes stub, clears unedited draft, persists cache
        val srvOpId = "op-srv-done"
        val harnessStub = InMemoryReceiptHarness(
            initialPendingOp = null,
            initialMessages = listOf(serverPendingStub(opId = srvOpId, ref = "P-SRV")),
            initialDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "已发出的文本",
                revision = 2L,
                pendingSubmitRevision = 2L,
                pendingOperationId = srvOpId
            ),
            initialQueued = listOf(QueuedOperationItem(operationId = srvOpId, reference = "P-SRV", receiptState = "uncertain"))
        )
        val srvCompleted = JSONObject()
            .put("sessionId", harnessStub.sid)
            .put("operation", JSONObject().put("operationId", srvOpId).put("state", "completed").put("reference", "P-SRV"))
        val stubOutcome = harnessStub.applyReceipt(srvOpId, srvCompleted)
        assertTrue(stubOutcome.handled)
        assertTrue(stubOutcome.isTerminal)
        assertTrue(harnessStub.operationsTbl.isEmpty())
        assertTrue("pending-$srvOpId stub must be removed when pending == null && completed", harnessStub.activeMessages.isEmpty())
        assertEquals(1, harnessStub.persistedCacheCount)
        assertTrue(harnessStub.queuedOperations.isEmpty())
        assertNull(harnessStub.draft.pendingOperationId)
        assertEquals("", harnessStub.draft.text)

        // Case 3: pending == null with server-only stub and terminal rejected/cancelled/skipped/expired/applied
        for (state in listOf("rejected", "cancelled", "skipped", "expired", "applied")) {
            val id = "op-stub-$state"
            val h = InMemoryReceiptHarness(
                initialPendingOp = null,
                initialMessages = listOf(serverPendingStub(opId = id, ref = "P-ST")),
                initialDraft = WorkbenchModels.SessionDraft(
                    sessionId = "antigravity:7242",
                    text = "保留或清空草稿",
                    revision = 5L,
                    pendingSubmitRevision = 5L,
                    pendingOperationId = id
                )
            )
            val res = JSONObject()
                .put("sessionId", h.sid)
                .put("operation", JSONObject().put("operationId", id).put("state", state).put("reference", "P-ST"))
            val out = h.applyReceipt(id, res)
            assertTrue(out.handled)
            assertTrue(out.isTerminal)
            assertTrue("pending-$id stub must be removed for $state", h.activeMessages.isEmpty())
            assertEquals(1, h.persistedCacheCount)
            assertNull(h.draft.pendingOperationId)
            if (state == "applied") {
                assertEquals("", h.draft.text)
            } else {
                assertEquals("保留或清空草稿", h.draft.text)
            }
        }
    }

    @Test
    fun freshUncertainReceiptReportedStillUncertainIsPreservedAndBackoffPreventsPollLoop() {
        val opId = "op-still-uncertain"
        val opRow = localUncertainOp(opId = opId, ref = "P-LIVE", text = "仍在核对中")
        val lockedDraft = WorkbenchModels.SessionDraft(
            sessionId = "antigravity:7242",
            text = "仍在核对中",
            revision = 7L,
            pendingSubmitRevision = 7L,
            pendingOperationId = opId
        )
        val harness = InMemoryReceiptHarness(
            initialPendingOp = opRow,
            initialMessages = listOf(JSONObject(opRow.toString())),
            initialDraft = lockedDraft
        )
        val uncertainReceipt = JSONObject()
            .put("sessionId", harness.sid)
            .put("operation", JSONObject().put("operationId", opId).put("state", "uncertain").put("reference", "P-LIVE"))

        val outcome = harness.applyReceipt(opId, uncertainReceipt)
        assertTrue(outcome.handled)
        assertFalse("Active uncertain receipt must NOT be treated as terminal", outcome.isTerminal)
        assertEquals("uncertain", outcome.effectiveState)
        assertEquals(1, harness.pendingOperations().size)
        assertEquals(1, harness.activeMessages.size)
        assertEquals("op-still-uncertain", harness.draft.pendingOperationId)
        assertEquals("仍在核对中", harness.draft.text)

        // Probe gate prevents tight poll loops with exponential backoff and clears on terminal convergence
        val gate = SilentReceiptProbeGate(baseCooldownMs = 30_000L, maxCooldownMs = 120_000L)
        val key = "${harness.sid}|$opId"
        val t0 = 1_000_000L
        assertTrue("First silent probe allowed", gate.tryAcquire(key, t0))
        assertFalse("Immediate repeat blocked", gate.tryAcquire(key, t0 + 2_000L))
        assertFalse("Still within 30s cooldown", gate.tryAcquire(key, t0 + 29_999L))
        assertTrue("Allowed after 30s", gate.tryAcquire(key, t0 + 30_000L))
        assertFalse("Second cooldown doubles to 60s", gate.tryAcquire(key, t0 + 89_999L))
        assertTrue("Allowed after 60s", gate.tryAcquire(key, t0 + 90_000L))
        assertFalse("Third cooldown doubles to 120s cap", gate.tryAcquire(key, t0 + 209_999L))
        assertTrue("Allowed after 120s cap", gate.tryAcquire(key, t0 + 210_000L))

        gate.clear(key)
        assertTrue("After clear on terminal state, key can be probed fresh", gate.tryAcquire(key, t0 + 210_001L))
    }

    @Test
    fun gatewaySettledUncertainNativeInputUnconfirmedAndWrongSessionGuardWorkCleanly() {
        // Gateway returns state=uncertain with waitReason=NATIVE_INPUT_UNCONFIRMED -> settled as skipped
        val opId = "op-unconfirmed"
        val opRow = localUncertainOp(opId = opId, ref = "P-UNC", text = "未确认送达的草稿")
        val harness = InMemoryReceiptHarness(
            initialPendingOp = opRow,
            initialMessages = listOf(JSONObject(opRow.toString())),
            initialDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "未确认送达的草稿",
                revision = 6L,
                pendingSubmitRevision = 6L,
                pendingOperationId = opId
            )
        )
        val unconfirmedReceipt = JSONObject()
            .put("sessionId", harness.sid)
            .put(
                "operation",
                JSONObject()
                    .put("operationId", opId)
                    .put("state", "uncertain")
                    .put("waitReason", "NATIVE_INPUT_UNCONFIRMED")
                    .put("reference", "P-UNC")
            )
        val outcome = harness.applyReceipt(opId, unconfirmedReceipt)
        assertTrue(outcome.handled)
        assertTrue(outcome.isTerminal)
        assertTrue(outcome.settledByGateway)
        assertEquals("skipped", outcome.effectiveState)
        assertTrue("operations_tbl must retire NATIVE_INPUT_UNCONFIRMED", harness.pendingOperations().isEmpty())
        assertTrue("Stale bubble must be removed", harness.activeMessages.isEmpty())
        assertNull("Draft lock must unlock", harness.draft.pendingOperationId)
        assertEquals("未确认送达的草稿", harness.draft.text)

        // Wrong session receipt must be ignored without mutating state
        val opOther = "op-other-sess"
        val opRowOther = localUncertainOp(opId = opOther, ref = "P-OTH", text = "本会话草稿")
        val harnessOther = InMemoryReceiptHarness(
            sid = "antigravity:7242",
            initialPendingOp = opRowOther,
            initialMessages = listOf(JSONObject(opRowOther.toString())),
            initialDraft = WorkbenchModels.SessionDraft(
                sessionId = "antigravity:7242",
                text = "本会话草稿",
                revision = 2L,
                pendingSubmitRevision = 2L,
                pendingOperationId = opOther
            )
        )
        val wrongSessionReceipt = JSONObject()
            .put("sessionId", "antigravity:different")
            .put("operation", JSONObject().put("operationId", opOther).put("state", "rejected"))
        val wrongOutcome = harnessOther.applyReceipt(opOther, wrongSessionReceipt)
        assertFalse(wrongOutcome.handled)
        assertEquals(1, harnessOther.pendingOperations().size)
        assertEquals(1, harnessOther.activeMessages.size)
        assertNotNull(harnessOther.draft.pendingOperationId)
    }

    @Test
    fun reconcileSubmittedDraftHandlesAllTerminalStatesAndNullSubmitRevisionSafely() {
        val draftWithoutRev = WorkbenchModels.SessionDraft(
            sessionId = "antigravity:7242",
            text = "被旧版本锁住的草稿",
            revision = 4L,
            pendingSubmitRevision = null,
            pendingOperationId = "op-legacy-lock"
        )
        for (st in listOf("rejected", "failed", "cancelled", "canceled", "skipped", "expired", "withdrawn")) {
            val unlocked = WorkbenchModels.reconcileSubmittedDraft(draftWithoutRev, "op-legacy-lock", st)
            assertNull("Must unlock pendingOperationId for $st even when pendingSubmitRevision is null", unlocked.pendingOperationId)
            assertEquals("被旧版本锁住的草稿", unlocked.text)
        }
        val completedNoRev = WorkbenchModels.reconcileSubmittedDraft(draftWithoutRev, "op-legacy-lock", "COMPLETED")
        assertNull(completedNoRev.pendingOperationId)
        assertEquals("Without pendingSubmitRevision, completed must unlock without wiping text", "被旧版本锁住的草稿", completedNoRev.text)
    }
}
