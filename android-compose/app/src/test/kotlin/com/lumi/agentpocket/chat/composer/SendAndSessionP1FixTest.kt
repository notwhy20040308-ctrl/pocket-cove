package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class SendAndSessionP1FixTest {

    // ---- P1-01: Definite rejection codes, 12k char guard, and 404 receipt draft unblock ----

    @Test
    fun definiteRejectCodesNeverLeaveDraftUncertainUnlessEarlierRouteFailed() {
        val invalidMsg = PocketHttp.ApiError(400, JSONObject().put("code", "INVALID_MESSAGE").put("message", "正文过长"))
        val relayRoute = PocketHttp.ApiError(404, JSONObject().put("code", "RELAY_ROUTE").put("message", "中继不支持"))
        val payloadTooLarge = PocketHttp.ApiError(413, JSONObject().put("code", "PAYLOAD_TOO_LARGE"))
        val unprocessable = PocketHttp.ApiError(422, JSONObject().put("code", "INVALID_STEER"))
        val forbidden = PocketHttp.ApiError(403, JSONObject().put("code", "FORBIDDEN"))
        val conflict = PocketHttp.ApiError(409, JSONObject().put("code", "TURN_CHANGED"))
        val nodeOffline = PocketHttp.ApiError(503, JSONObject().put("code", "NODE_OFFLINE"))

        assertTrue(PocketHttp.wasDefinitelyRejected(invalidMsg))
        assertTrue(PocketHttp.wasDefinitelyRejected(relayRoute))
        assertTrue(PocketHttp.wasDefinitelyRejected(payloadTooLarge))
        assertTrue(PocketHttp.wasDefinitelyRejected(unprocessable))
        assertTrue(PocketHttp.wasDefinitelyRejected(forbidden))
        assertTrue(PocketHttp.wasDefinitelyRejected(conflict))
        assertTrue(PocketHttp.wasDefinitelyRejected(nodeOffline))

        // Earlier route failed -> must remain uncertain so we never risk double-send
        val relayAfterEarlierFail = PocketHttp.ApiError(
            404,
            JSONObject().put("code", "RELAY_ROUTE"),
            true
        )
        val invalidAfterEarlierFail = PocketHttp.ApiError(
            400,
            JSONObject().put("code", "INVALID_MESSAGE"),
            true
        )
        val opConflict = PocketHttp.ApiError(409, JSONObject().put("code", "OP_CONFLICT"))
        val serverError = PocketHttp.ApiError(502, JSONObject().put("code", "DELIVERY_UNCERTAIN"))
        val generic404 = PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))

        assertFalse(PocketHttp.wasDefinitelyRejected(relayAfterEarlierFail))
        assertFalse(PocketHttp.wasDefinitelyRejected(invalidAfterEarlierFail))
        assertFalse(PocketHttp.wasDefinitelyRejected(opConflict))
        assertFalse(PocketHttp.wasDefinitelyRejected(serverError))
        assertFalse(PocketHttp.wasDefinitelyRejected(generic404))
        assertFalse(PocketHttp.wasDefinitelyRejected(null))
    }

    @Test
    fun messageLengthGuardRejectsOver12000CharsWithoutMutatingDraft() {
        val exactLimit = "a".repeat(SessionSendController.MAX_MESSAGE_TEXT_LENGTH)
        val overLimit = "a".repeat(SessionSendController.MAX_MESSAGE_TEXT_LENGTH + 1)

        assertFalse(SessionSendController.isMessageTextTooLong(exactLimit))
        assertNull(SessionSendController.validateMessageLengthError(exactLimit))

        assertTrue(SessionSendController.isMessageTextTooLong(overLimit))
        assertEquals(
            "消息超过 12,000 字上限，请精简后再发",
            SessionSendController.validateMessageLengthError(overLimit)
        )
    }

    @Test
    fun missingReceiptReleasesOnlyItsOwnDraftAndPreservesLaterEdits() {
        val lockedDraft = WorkbenchModels.SessionDraft(
            sessionId = "codex:sess-1",
            text = "trimmed text ready to resend",
            revision = 5L,
            pendingSubmitRevision = 5L,
            pendingOperationId = "stuck-op-1"
        )
        assertNull(SessionSendController.unlockMissingDraft(lockedDraft, "another-op", null))
        assertNull(SessionSendController.unlockMissingDraft(lockedDraft, "stuck-op-1", "stuck-op-1"))
        val edited = lockedDraft.copy(text = "刚补充的内容", revision = 6L)
        val settled = SessionSendController.unlockMissingDraft(edited, "stuck-op-1", null)!!
        assertEquals(edited.copy(pendingOperationId = null, pendingSubmitRevision = null), settled)
    }

    // ---- P1-02: Per-session sendingOperations isolation ----

    @Test
    fun perSessionSendingStateIsolatesSessionsAndClearsEvenWhenBackgrounded() {
        val sessionA = PocketModels.SessionItem().apply { id = "codex:A" }
        val sessionB = PocketModels.SessionItem().apply { id = "codex:B" }

        val initial = AgentPocketUiState(activeSession = sessionA)
        assertFalse(initial.sending)
        assertFalse(initial.isSending("codex:A"))
        assertFalse(initial.isSending("codex:B"))

        // Start sending in A
        val sendingA = initial.copy(sendingOperations = initial.sendingOperations + ("codex:A" to "op-a"))
        assertTrue(sendingA.sending)
        assertTrue(sendingA.isSending("codex:A"))
        assertFalse(sendingA.isSending("codex:B"))

        // Switch active session to B while A is still in-flight -> B must NOT be blocked
        val switchedToB = sendingA.copy(activeSession = sessionB)
        assertFalse(switchedToB.sending)
        assertFalse(switchedToB.isSending("codex:B"))
        assertTrue(switchedToB.isSending("codex:A"))

        // A completes/errors while B is visible -> A is removed unconditionally
        val afterAFinished = switchedToB.copy(sendingOperations = switchedToB.sendingOperations - "codex:A")
        assertFalse(afterAFinished.isSending("codex:A"))
        assertFalse(afterAFinished.isSending("codex:B"))

        // Switch back to A -> A is unlocked and ready to send
        val backToA = afterAFinished.copy(activeSession = sessionA)
        assertFalse(backToA.sending)
        assertFalse(backToA.isSending("codex:A"))
    }

    // ---- P1-03 & P2-15: Session-scoped composer banner & unified submit plan ----

    @Test
    fun composerBannerIsScopedToSessionAndAppliedConsistentlyByUnifiedSubmit() {
        val turnFromA = PocketModels.TurnNode().apply {
            id = "turn-a-1"
            role = "assistant"
            fullText = "来自会话 A 的重要结论\n第二行内容"
            status = "final"
        }
        val bannerA = ComposerBanner(
            sessionId = "codex:A",
            kind = ComposerBannerKind.QUOTE,
            turn = turnFromA
        )

        // Switching to session B must ignore A's banner completely
        assertNull(ComposerBannerLogic.activeBannerForSession(bannerA, "codex:B"))
        val planForB = ComposerBannerLogic.buildSubmitPlan(
            banner = bannerA,
            currentSessionId = "codex:B",
            rawText = "发给会话 B 的正文",
            wireMode = "queue"
        )
        assertEquals(
            ComposerSubmitPlan.SendMessage("发给会话 B 的正文", "queue"),
            planForB
        )

        // Same session A applies the quote prefix (used identically by main composer & long editor)
        assertNotNull(ComposerBannerLogic.activeBannerForSession(bannerA, "codex:A"))
        val planForA = ComposerBannerLogic.buildSubmitPlan(
            banner = bannerA,
            currentSessionId = "codex:A",
            rawText = "继续追问一下",
            wireMode = "steer"
        )
        assertTrue(planForA is ComposerSubmitPlan.SendMessage)
        val sendA = planForA as ComposerSubmitPlan.SendMessage
        assertEquals("steer", sendA.wireMode)
        assertTrue(sendA.text.startsWith("> 引用：来自会话 A 的重要结论 第二行内容\n\n继续追问一下"))

        // RE_EDIT unchanged already-sent turn is rejected; edited turn is accepted
        val reEditBanner = ComposerBanner(
            sessionId = "codex:A",
            kind = ComposerBannerKind.RE_EDIT,
            turn = PocketModels.TurnNode().apply {
                id = "turn-u-1"
                role = "user"
                fullText = "原始问题"
                status = "final"
            }
        )
        val unchangedPlan = ComposerBannerLogic.buildSubmitPlan(reEditBanner, "codex:A", " 原始问题 ", "queue")
        assertTrue(unchangedPlan is ComposerSubmitPlan.Reject)
        val changedPlan = ComposerBannerLogic.buildSubmitPlan(reEditBanner, "codex:A", "修改后的问题", "queue")
        assertEquals(ComposerSubmitPlan.SendMessage("修改后的问题", "queue"), changedPlan)

        // INPLACE_EDIT produces InPlaceEdit plan with trimmed text
        val inPlaceBanner = ComposerBanner(
            sessionId = "codex:A",
            kind = ComposerBannerKind.INPLACE_EDIT,
            turn = PocketModels.TurnNode().apply {
                id = "turn-u-2"
                role = "user"
                fullText = "旧问题"
                status = "final"
            }
        )
        val inPlacePlan = ComposerBannerLogic.buildSubmitPlan(inPlaceBanner, "codex:A", "  新问题  ", "queue")
        assertEquals(ComposerSubmitPlan.InPlaceEdit("turn-u-2", "新问题"), inPlacePlan)
    }

    // ---- P1-04: Lumi emergency stop & Codex interrupt wire contract ----

    @Test
    fun stopPayloadAndResponseParsingAlignWithGatewayContract() {
        val lumiBody = SessionSendController.buildStopRequestBody(
            operationId = "op-lumi-1",
            capabilities = listOf("send", "emergencyStop"),
            currentTurnId = "turn-should-not-be-sent"
        )
        assertEquals("op-lumi-1", lumiBody.getString("operationId"))
        assertEquals("emergency_stop", lumiBody.getString("mode"))
        assertFalse(lumiBody.has("expectedTurnId"))

        val codexBody = SessionSendController.buildStopRequestBody(
            operationId = "op-codex-1",
            capabilities = listOf("send", "interruptTurn"),
            currentTurnId = "turn-42"
        )
        assertEquals("op-codex-1", codexBody.getString("operationId"))
        assertEquals("interrupt_turn", codexBody.getString("mode"))
        assertEquals("turn-42", codexBody.getString("expectedTurnId"))

        val failedOutcome = SessionSendController.parseStopResponse(
            JSONObject()
                .put("stopped", false)
                .put("effective", "queue_only")
                .put("clearedQueueCount", 2),
            isInterrupt = false
        )
        assertFalse(failedOutcome.stopped)
        assertEquals("queue_only", failedOutcome.effective)
        assertTrue(failedOutcome.toastMessage.contains("未中断"))

        val successOutcome = SessionSendController.parseStopResponse(
            JSONObject()
                .put("stopped", true)
                .put("effective", "native_interrupt")
                .put("detail", "露米紧急中断已生效"),
            isInterrupt = false
        )
        assertTrue(successOutcome.stopped)
        assertEquals("native_interrupt", successOutcome.effective)
        assertEquals("露米紧急中断已生效", successOutcome.toastMessage)
    }

    @Test
    fun pauseAndEditContractsSupportClearQueueAndRecalledInputParsing() {
        val clearBody = SessionSendController.buildStopRequestBody(
            operationId = "op-ag-1",
            capabilities = listOf("read", "observe", "send", "interruptTurn"),
            currentTurnId = "exec-ag-9",
            clearQueue = true
        )
        assertEquals("interrupt_turn", clearBody.getString("mode"))
        assertEquals("exec-ag-9", clearBody.getString("expectedTurnId"))
        assertTrue(clearBody.getBoolean("clearQueue"))

        // Parse recalledInput from /interrupt response
        val recalledFromInterrupt = SessionSendController.parseRecalledInput(
            JSONObject()
                .put("stopped", true)
                .put("effective", "native_interrupt")
                .put(
                    "recalledInput",
                    JSONObject()
                        .put("source", "interrupted_turn")
                        .put("operationId", "op-prev-1")
                        .put("reference", "P-GA")
                        .put("text", "帮我把按钮改宽一点")
                )
        )
        assertNotNull(recalledFromInterrupt)
        assertEquals("interrupted_turn", recalledFromInterrupt!!.source)
        assertEquals("P-GA", recalledFromInterrupt.reference)
        assertEquals("帮我把按钮改宽一点", recalledFromInterrupt.text)

        // Parse recalled text from queueAction cancel operation receipt
        val recalledFromCancel = SessionSendController.parseRecalledInput(
            JSONObject().put(
                "operation",
                JSONObject()
                    .put("operationId", "op-q-1")
                    .put("reference", "P-GB")
                    .put("text", "排队中的补充要求")
            )
        )
        assertNotNull(recalledFromCancel)
        assertEquals("queued", recalledFromCancel!!.source)
        assertEquals("排队中的补充要求", recalledFromCancel.text)

        // Merge recalled text cleanly without losing user-typed draft
        assertEquals("旧输入", SessionSendController.mergeRecalledText("", "旧输入"))
        assertEquals("旧输入", SessionSendController.mergeRecalledText("  旧输入 ", "旧输入"))
        assertEquals("旧输入\n补充一句", SessionSendController.mergeRecalledText("补充一句", "旧输入"))

        // Cancelled turn allows immediate resubmit even unchanged
        val cancelledBanner = ComposerBanner(
            sessionId = "antigravity:s1",
            kind = ComposerBannerKind.RE_EDIT,
            turn = PocketModels.TurnNode().apply {
                role = "user"
                fullText = "原本要发的话"
                status = "cancelled"
            }
        )
        val plan = ComposerBannerLogic.buildSubmitPlan(cancelledBanner, "antigravity:s1", "原本要发的话", "queue")
        assertEquals(ComposerSubmitPlan.SendMessage("原本要发的话", "queue"), plan)
    }

    // ---- P1-08: Offline-to-online SSE reconnect trigger guard ----

    @Test
    fun sseReconnectRecoveryTriggersOncePerOfflineTransitionAndHonorsGeneration() {
        val flag = AtomicBoolean(false)

        // Already online -> never triggers and leaves flag untouched
        assertFalse(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = false,
                isOnline = true,
                activeSessionId = "codex:1",
                streamSessionId = "codex:1",
                streamAccountGeneration = 3,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
        assertFalse(flag.get())

        // Stale account generation -> rejected
        assertFalse(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = false,
                isOnline = false,
                activeSessionId = "codex:1",
                streamSessionId = "codex:1",
                streamAccountGeneration = 2,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
        assertFalse(flag.get())

        // Different active session -> rejected
        assertFalse(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = false,
                isOnline = false,
                activeSessionId = "codex:2",
                streamSessionId = "codex:1",
                streamAccountGeneration = 3,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
        assertFalse(flag.get())

        // Stopped stream -> rejected
        assertFalse(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = true,
                isOnline = false,
                activeSessionId = "codex:1",
                streamSessionId = "codex:1",
                streamAccountGeneration = 3,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
        assertFalse(flag.get())

        // Valid offline->connected transition -> triggers exactly once
        assertTrue(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = false,
                isOnline = false,
                activeSessionId = "codex:1",
                streamSessionId = "codex:1",
                streamAccountGeneration = 3,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
        assertTrue(flag.get())

        // Second call on same stream instance -> guarded against looping
        assertFalse(
            SessionHistoryController.shouldRecoverOnlineOnSse(
                isStopped = false,
                isOnline = false,
                activeSessionId = "codex:1",
                streamSessionId = "codex:1",
                streamAccountGeneration = 3,
                currentAccountGeneration = 3,
                recoveryTriggered = flag
            )
        )
    }

    // ---- P-CU: Server single-source-of-truth pending reconciliation & process-freeze watchdog guard ----

    @Test
    fun reconcileLocalPendingWithServerTruthRetiresEditedAndSupersededZombieOps() {
        val t0 = 1_795_696_680_000L // e.g. 20:38 P-CO
        val tNewTurn = t0 + 88_000L // e.g. 20:39:28 edited turn / reply
        val now = t0 + 900_000L     // e.g. 20:53

        // 1. Server authoritative pendingOperations is empty + newer formal message landed -> retire uncertain zombie (P-CO)
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_COMPLETED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-pco",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = tNewTurn,
                nowMs = now
            )
        )

        // 2. Accepted/queued phone message edited on PC -> server pendingOperations no longer lists it -> retire immediately
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_COMPLETED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-edited",
                opStatus = "queued",
                opReceiptState = "queued",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0,
                nowMs = t0 + 3_000L
            )
        )

        // 3. Operation still explicitly listed in server pendingOperations -> ALWAYS retain
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-still-queued",
                opStatus = "queued",
                opReceiptState = "queued",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = setOf("op-still-queued"),
                latestFormalMessageMs = tNewTurn,
                nowMs = now
            )
        )

        // 4. Server-receipted uncertain send (has P-xxx reference) with NO newer formal messages yet -> keep visible so user can recheck
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-lost-net",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 5_000L,
                nowMs = now,
                opReference = "P-LOST"
            )
        )

        // 5. Watchdog freeze detection distinguishes OS cached-app freeze from real main-thread stall
        assertFalse(AppLogManager.isLikelyProcessFreeze(actualSleepMs = 1_520L, expectedIntervalMs = 1_500L))
        assertTrue(AppLogManager.isLikelyProcessFreeze(actualSleepMs = 6_588L, expectedIntervalMs = 1_500L))
    }

    @Test
    fun iss319RetainsJustAcceptedInlineSendDuringEchoGraceAndHonorsTruncatedPendingList() {
        val t0 = 1_796_320_000_000L

        // 1. Just-accepted message (5s ago) absent from empty pendingOperations while native history
        //    has not echoed yet -> MUST retain so re-entering chat never blanks for 4-5 seconds.
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-iss319-accepted",
                opStatus = "accepted",
                opReceiptState = "accepted",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 2_000L,
                nowMs = t0 + 5_000L,
                keepInStream = true
            )
        )

        // 2. Once past echo grace (25s) or superseded by a newer formal turn -> retires cleanly.
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_COMPLETED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-iss319-expired",
                opStatus = "accepted",
                opReceiptState = "accepted",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 2_000L,
                nowMs = t0 + 25_000L,
                keepInStream = true
            )
        )
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_COMPLETED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-iss319-superseded",
                opStatus = "accepted",
                opReceiptState = "accepted",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 + 4_000L,
                nowMs = t0 + 5_000L,
                keepInStream = true
            )
        )

        // 3. Truncated server pendingOperations list must NEVER retire missing queued operations.
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-iss319-truncated",
                opStatus = "queued",
                opReceiptState = "queued",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0,
                nowMs = t0 + 30_000L,
                pendingListTruncated = true
            )
        )

        // 4. Cancelled / rejected operations ALWAYS retire immediately even within echo grace.
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_COMPLETED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "op-iss319-cancelled",
                opStatus = "cancelled",
                opReceiptState = "cancelled",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 1_000L,
                nowMs = t0 + 2_000L,
                keepInStream = true,
                pendingListTruncated = true
            )
        )

        // 5. Frame-0 openChat cache hydration overlays recent accepted inline send, not stale ones.
        assertTrue(
            MessageReconcile.shouldOverlayRecentAcceptedInlineOnOpen(
                opStatus = "accepted",
                opReceiptState = "accepted",
                keepInStream = true,
                opCreatedAtMs = t0,
                hasDisplayedCache = true,
                alreadyInCache = false,
                isOnline = true,
                nowMs = t0 + 4_000L
            )
        )
        assertFalse(
            MessageReconcile.shouldOverlayRecentAcceptedInlineOnOpen(
                opStatus = "accepted",
                opReceiptState = "accepted",
                keepInStream = true,
                opCreatedAtMs = t0,
                hasDisplayedCache = true,
                alreadyInCache = false,
                isOnline = true,
                nowMs = t0 + 30_000L
            )
        )
        assertFalse(
            MessageReconcile.shouldOverlayRecentAcceptedInlineOnOpen(
                opStatus = "accepted",
                opReceiptState = "accepted",
                keepInStream = true,
                opCreatedAtMs = t0,
                hasDisplayedCache = true,
                alreadyInCache = true,
                isOnline = true,
                nowMs = t0 + 4_000L
            )
        )

    }

    @Test
    fun iss320IdleTailReconcileStartsFastAndDetectsMissingFinalAssistantReply() {
        assertTrue(
            "First idle tail reconcile delay must be <= 100ms (got ${IDLE_TAIL_RECONCILE_DELAYS_MS.firstOrNull()})",
            IDLE_TAIL_RECONCILE_DELAYS_MS.isNotEmpty() && IDLE_TAIL_RECONCILE_DELAYS_MS[0] <= 100L
        )
        assertTrue(
            "Idle tail reconcile must retry at least 3 times to catch late upstream flushes",
            IDLE_TAIL_RECONCILE_DELAYS_MS.size >= 3
        )

        val prevAssistant = JSONObject().put("id", "a1").put("role", "assistant").put("status", "final").put("text", "上一轮回复")
        val latestUser = JSONObject().put("id", "u2").put("role", "user").put("status", "final").put("text", "新一轮提问")
        val commentary = JSONObject().put("id", "a2c").put("role", "assistant").put("status", "final").put("text", "正在排查")
            .put("meta", JSONObject().put("phase", "commentary"))
        val streaming = JSONObject().put("id", "a2s").put("role", "assistant").put("status", "streaming").put("text", "半截")
        val finalReply = JSONObject().put("id", "a2f").put("role", "assistant").put("status", "final").put("text", "本轮最终结论")

        // Idle arrived before final reply for latest user turn -> false (defer notification, poll immediately)
        assertFalse(hasFinalAssistantReplyForLatestTurn(listOf(prevAssistant, latestUser)))
        assertFalse(hasFinalAssistantReplyForLatestTurn(listOf(prevAssistant, latestUser, commentary)))
        assertFalse(hasFinalAssistantReplyForLatestTurn(listOf(prevAssistant, latestUser, streaming)))

        // Final reply landed after latest user turn -> true
        assertTrue(hasFinalAssistantReplyForLatestTurn(listOf(prevAssistant, latestUser, commentary, finalReply)))
    }

    @Test
    fun iss320UnknownStatusDoesNotArchiveOrFireCompletionAndRespectsTruncatedPending() {
        val activeProgress = RunProgressModels.RunProgressSnapshot(
            platform = "antigravity",
            status = "running",
            turnId = "turn-42"
        )
        val runningState = AgentPocketUiState(
            chatStatus = "running",
            currentTurnId = "turn-42",
            runProgress = activeProgress
        )
        var savedCount = 0
        val unknownOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = runningState,
            sid = "antigravity:s-1",
            payload = JSONObject().put("status", "unknown"),
            onSaveRunProgress = { savedCount += 1 }
        )
        assertFalse("unknown status must NOT set becameInactive", unknownOutcome.becameInactive)
        assertFalse("unknown status must NOT set transitionedFromActive", unknownOutcome.transitionedFromActive)
        assertEquals(0, savedCount)
        assertNotNull("unknown status must preserve active runProgress", unknownOutcome.state.runProgress)
        assertNull("unknown status must NOT archive runProgress as completed", unknownOutcome.state.lastCompletedRunProgress)
        assertEquals("turn-42", unknownOutcome.state.currentTurnId)

        // When confirmed idle arrives after transient unknown, completion & archiving proceed normally
        val idleAfterUnknown = SessionStreamEventProcessor.applyStatusEventState(
            current = unknownOutcome.state,
            sid = "antigravity:s-1",
            payload = JSONObject().put("status", "idle"),
            onSaveRunProgress = { savedCount += 1 }
        )
        assertTrue("confirmed idle must set becameInactive", idleAfterUnknown.becameInactive)
        assertTrue("idle after running->unknown must still trigger transitionedFromActive", idleAfterUnknown.transitionedFromActive)
        assertEquals(1, savedCount)
        assertNull(idleAfterUnknown.state.runProgress)
        assertEquals("completed", idleAfterUnknown.state.lastCompletedRunProgress?.status)

        // Truncated pendingOperations from SSE status must merge server items AND retain missing local queued ops
        val localQueued = listOf(
            JSONObject()
                .put("operationId", "op-local-13")
                .put("status", "queued")
                .put("receiptState", "queued")
                .put("text", "第 13 条排队消息")
                .put("timestampMs", System.currentTimeMillis())
        )
        val serverHead = JSONObject()
            .put("operationId", "op-srv-1")
            .put("receiptState", "queued")
            .put("text", "第 1 条服务端排队消息")
        val truncatedPayload = JSONObject()
            .put("pendingOperations", org.json.JSONArray().put(serverHead))
            .put("pendingOperationsTruncated", true)
        val reconciled = SessionStreamEventProcessor.reconcileQueuedFromStatusPayload(
            payload = truncatedPayload,
            localPending = localQueued,
            formalSigs = emptyList()
        )
        assertNotNull(reconciled)
        assertTrue(
            "Truncated pendingOperations must keep server item op-srv-1",
            reconciled!!.any { it.operationId == "op-srv-1" }
        )
        assertTrue(
            "Truncated pendingOperations must retain local queued op-local-13",
            reconciled.any { it.operationId == "op-local-13" }
        )
        val authoritativeEmptyPayload = JSONObject()
            .put("pendingOperations", org.json.JSONArray())
            .put("pendingOperationsTruncated", false)
        val reconciledAuthoritative = SessionStreamEventProcessor.reconcileQueuedFromStatusPayload(
            payload = authoritativeEmptyPayload,
            localPending = localQueued,
            formalSigs = emptyList()
        )
        assertNotNull(reconciledAuthoritative)
        assertTrue(
            "Non-truncated empty pendingOperations must retire op-local-13",
            reconciledAuthoritative!!.isEmpty()
        )
    }

    // ---- P-CZ: SSE status.capabilities add/revoke & queue-action nested operation draft safety ----

    @Test
    fun sseStatusCapabilitiesUpdateAndQueueActionNeverMistakenlyClearDraft() {
        val base = PocketModels.SessionItem().apply {
            id = "codex:s-1"
            status = "running"
            capabilities.addAll(listOf("send", "interruptTurn", "cancelQueued"))
        }
        // Revoke interruptTurn & cancelQueued when turn transitions
        val revoked = base.withStatusAndCapabilities("idle", listOf("send"))
        assertEquals("idle", revoked.status)
        assertEquals(setOf("send"), revoked.capabilities)

        // Dynamically add interruptTurn & cancelQueued on next running turn
        val added = revoked.withStatusAndCapabilities("running", listOf("send", "interruptTurn", "cancelQueued"))
        assertEquals("running", added.status)
        assertTrue("interruptTurn" in added.capabilities)
        assertTrue("cancelQueued" in added.capabilities)

        // Nested operation.queueDisposition=skipped beats top-level res.state=completed
        val skipRes = JSONObject()
            .put("ok", true)
            .put("state", "completed")
            .put("operation", JSONObject().put("operationId", "op-skip").put("queueDisposition", "skipped"))
        val skipParsed = SessionSendController.parseOperationReceipt(skipRes, fallbackState = "uncertain")
        val skipState = SessionSendController.resolveQueueActionReceiptState("skip", skipParsed)
        assertEquals("skipped", skipState)

        // Skipped queue action unlocks draft lock WITHOUT wiping user draft text
        val lockedDraft = WorkbenchModels.SessionDraft(
            sessionId = "codex:s-1",
            text = "keep my unsent text",
            revision = 3L,
            pendingSubmitRevision = 3L,
            pendingOperationId = "op-skip"
        )
        val afterSkip = WorkbenchModels.reconcileSubmittedDraft(lockedDraft, "op-skip", skipState)
        assertEquals("keep my unsent text", afterSkip.text)
        assertNull(afterSkip.pendingOperationId)

        // Verify returning nested uncertain never enters completed and never clears draft
        val verifyRes = JSONObject()
            .put("ok", true)
            .put("state", "completed")
            .put("operation", JSONObject().put("operationId", "op-ver").put("receiptState", "uncertain"))
        val verifyParsed = SessionSendController.parseOperationReceipt(verifyRes, fallbackState = "uncertain")
        val verifyState = SessionSendController.resolveQueueActionReceiptState("verify", verifyParsed)
        assertEquals("uncertain", verifyState)
        val afterVerify = WorkbenchModels.reconcileSubmittedDraft(
            lockedDraft.copy(pendingOperationId = "op-ver"),
            "op-ver",
            verifyState
        )
        assertEquals("keep my unsent text", afterVerify.text)
        assertEquals("op-ver", afterVerify.pendingOperationId)
    }

    // ---- ISS-031: 409 DELIVERY_UNCERTAIN / startUnconfirmed must stay uncertain, never fake TURN_CHANGED ----

    @Test
    fun deliveryUncertain409IsNotDefiniteRejectionOrTurnConflictAndSettlesDraftWhenConfirmed() {
        val startUnconfirmed409 = PocketHttp.ApiError(
            409,
            JSONObject()
                .put("error", "DELIVERY_UNCERTAIN")
                .put("startUnconfirmed", true)
                .put("message", "原会话同时开始了新一轮。发信已提交，开轮结果待核对，请使用原回执查看。")
        )
        assertFalse(PocketHttp.wasDefinitelyRejected(startUnconfirmed409))
        assertTrue(SessionSendController.isUncertainSubmissionError(startUnconfirmed409))
        assertFalse(SessionSendController.isTurnConflictError("steer", startUnconfirmed409))

        // True TURN_CHANGED 409 still triggers turn conflict & definite rejection
        val realTurnChanged = PocketHttp.ApiError(
            409,
            JSONObject().put("error", "TURN_CHANGED").put("message", "原轮已变化")
        )
        assertTrue(PocketHttp.wasDefinitelyRejected(realTurnChanged))
        assertFalse(SessionSendController.isUncertainSubmissionError(realTurnChanged))
        assertTrue(SessionSendController.isTurnConflictError("steer", realTurnChanged))

        // Other 409 business rejections (e.g., TURN_IDLE) are rejected but NOT mislabeled as TURN_CHANGED
        val idleTurn = PocketHttp.ApiError(
            409,
            JSONObject().put("error", "TURN_IDLE").put("message", "当前没有进行中的回复")
        )
        assertTrue(PocketHttp.wasDefinitelyRejected(idleTurn))
        assertFalse(SessionSendController.isTurnConflictError("steer", idleTurn))

        // Draft stays locked on uncertain (preserving pendingOperationId) and clears cleanly once server confirms completed
        val submitted = WorkbenchModels.SessionDraft(
            sessionId = "antigravity:7242",
            text = "这种gpt启动方式是为了什么呢",
            revision = 7L,
            pendingSubmitRevision = 7L,
            pendingOperationId = "op-pe8"
        )
        val duringUncertain = WorkbenchModels.reconcileSubmittedDraft(submitted, "op-pe8", "uncertain")
        assertEquals("op-pe8", duringUncertain.pendingOperationId)
        assertEquals("这种gpt启动方式是为了什么呢", duringUncertain.text)

        val afterConfirmed = WorkbenchModels.reconcileSubmittedDraft(duringUncertain, "op-pe8", "completed")
        assertNull(afterConfirmed.pendingOperationId)
        assertNull(afterConfirmed.pendingSubmitRevision)
        assertEquals("", afterConfirmed.text)
    }

    @Test
    fun p36d_uncertainPendingDraftNeverDeadlocksEditedNewMessageOrGatewaySettledSteer() {
        val original = WorkbenchModels.SessionDraft(
            sessionId = "antigravity:abcd1234",
            text = "连网关都连不上呢",
            revision = 4L,
            pendingSubmitRevision = 4L,
            pendingOperationId = "op-p36d"
        )
        // Same unedited draft stays protected against accidental duplicate double-tap
        assertFalse(shouldUnlockEditedPendingDraft(original, "antigravity:abcd1234"))

        // Once the user edits the draft to a new message, composer must unlock instead of looping on P-36D
        val editedNewMsg = original.copy(text = "……升级不了啊", revision = 5L)
        assertTrue(shouldUnlockEditedPendingDraft(editedNewMsg, "antigravity:abcd1234"))
        assertFalse(shouldUnlockEditedPendingDraft(editedNewMsg, "antigravity:other"))

        // When gateway settles an uncertain op to NATIVE_INPUT_UNCONFIRMED or released/skipped, draft unlocks while keeping text
        assertEquals("uncertain", effectiveDraftReceiptState("uncertain", "", ""))
        assertEquals("skipped", effectiveDraftReceiptState("uncertain", "NATIVE_INPUT_UNCONFIRMED", ""))
        assertEquals("skipped", effectiveDraftReceiptState("uncertain", "", "released"))
        assertEquals("skipped", effectiveDraftReceiptState("uncertain", "", "skipped"))
        val unlocked = WorkbenchModels.reconcileSubmittedDraft(
            editedNewMsg,
            "op-p36d",
            effectiveDraftReceiptState("uncertain", "NATIVE_INPUT_UNCONFIRMED", "")
        )
        assertNull(unlocked.pendingOperationId)
        assertNull(unlocked.pendingSubmitRevision)
        assertEquals("……升级不了啊", unlocked.text)
    }

    @Test
    fun p374_orphanLocalUncertainWithoutServerReceiptConvergesToFailedWithRetryAndClear() {
        val t0 = 1_796_730_420_000L // 19:47 during gateway switch downtime

        // 1. Within 15s grace window after submit -> retain briefly so brief reconnect races don't falsely fail
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "383a55aa-0000-0000-0000-000000000001",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 60_000L,
                nowMs = t0 + 8_000L,
                opReference = ""
            )
        )

        // 2. Actively in-flight POST or truncated server pending list -> must retain
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "383a55aa-0000-0000-0000-000000000001",
                opStatus = "sending",
                opReceiptState = "sending",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 60_000L,
                nowMs = t0 + 30_000L,
                opReference = "",
                isActivelySending = true
            )
        )
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "383a55aa-0000-0000-0000-000000000001",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 60_000L,
                nowMs = t0 + 26L * 60_000L,
                pendingListTruncated = true,
                opReference = ""
            )
        )

        // 3. P-374 exact counterexample: NO server P-xxx reference (only local #383A55), authoritative
        //    pendingOperations=[] and absent from formal history past grace -> converges to MARK_FAILED!
        assertEquals(
            MessageReconcile.PendingSyncDecision.MARK_FAILED,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "383a55aa-0000-0000-0000-000000000001",
                opStatus = "uncertain",
                opReceiptState = "uncertain",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 60_000L,
                nowMs = t0 + 26L * 60_000L,
                opReference = ""
            )
        )

        // 4. Once failed, stays overlaid across reloads until user retries or clears; draft unlocks keeping text
        assertEquals(
            MessageReconcile.PendingSyncDecision.RETAIN,
            MessageReconcile.reconcileLocalPendingWithServerTruth(
                opId = "383a55aa-0000-0000-0000-000000000001",
                opStatus = "failed",
                opReceiptState = "failed",
                opCreatedAtMs = t0,
                hasAuthoritativePendingList = true,
                serverPendingOpIds = emptySet(),
                latestFormalMessageMs = t0 - 60_000L,
                nowMs = t0 + 30L * 60_000L,
                opReference = ""
            )
        )
        assertTrue(
            MessageReconcile.shouldOverlayPendingOnOpen(
                opStatus = "failed",
                opReceiptState = "failed",
                hasDisplayedCache = true,
                alreadyInCache = false,
                isOnline = true
            )
        )
        val stuckDraft = WorkbenchModels.SessionDraft(
            sessionId = "antigravity:7242",
            text = "gpt给副统筹就好了啊",
            revision = 3L,
            pendingSubmitRevision = 3L,
            pendingOperationId = "383a55aa-0000-0000-0000-000000000001"
        )
        val failedDraft = WorkbenchModels.reconcileSubmittedDraft(
            stuckDraft,
            "383a55aa-0000-0000-0000-000000000001",
            "failed"
        )
        assertNull(failedDraft.pendingOperationId)
        assertNull(failedDraft.pendingSubmitRevision)
        assertEquals("gpt给副统筹就好了啊", failedDraft.text)

        // 5. Failed bubble metadata, inspector actions, and 404 skip local cleanup
        assertEquals("发送失败 · #383A55", formatTurnInspectorMeta("failed", "#383A55"))
        assertTrue("failed" in ChatEditBannerState.NOT_SENT_STATUSES)
        val policy = TurnInspectorPolicy(
            platform = ChatPlatformRegistry.Native.resolve("antigravity"),
            online = true,
            writable = true,
            canInPlaceEdit = true,
            canCancelQueued = true
        )
        val failedNode = PocketModels.TurnNode().apply {
            id = "local-383a55aa"
            role = "user"
            fullText = "gpt给副统筹就好了啊"
            status = "failed"
            operationId = "383a55aa-0000-0000-0000-000000000001"
        }
        assertTrue(policy.isFailedLocalSend(failedNode))
        assertFalse(policy.hasUncertainReceipt(failedNode))
        val dock = policy.dockActions(
            node = failedNode,
            hasQuestionAnswer = false,
            hasCopyText = true,
            gatewayCoversResend = false
        )
        assertTrue(TurnInspectorAction.EDIT_AND_RESEND in dock)
        assertFalse(TurnInspectorAction.EDIT_IN_PLACE in dock)
        assertFalse(TurnInspectorAction.CHECK_RECEIPT in dock)

        val notFound404 = PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
        val retryable503 = PocketHttp.ApiError(503, JSONObject().put("code", "UPSTREAM_UNAVAILABLE").put("retryable", true))
        assertTrue(shouldTreatQueueSkipNotFoundAsLocalCleanup(notFound404))
        assertFalse(shouldTreatQueueSkipNotFoundAsLocalCleanup(retryable503))
    }
}
