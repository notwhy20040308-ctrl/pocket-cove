package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedOperationsTrayTest {

    @Test
    fun buildQueuedList_authoritativeMergesFullLocalTextAndExcludesCommitted() {
        val local = listOf(
            JSONObject()
                .put("operationId", "op-1")
                .put("reference", "P-H0")
                .put("text", "这是一条很长的本地原文内容，超过服务端预览截断长度")
                .put("status", "accepted")
                .put("receiptState", "accepted"),
            JSONObject()
                .put("operationId", "op-committed")
                .put("reference", "P-OLD")
                .put("text", "已落盘的消息")
                .put("status", "queued")
                .put("receiptState", "queued")
        )
        val server = listOf(
            JSONObject()
                .put("operationId", "op-1")
                .put("reference", "P-H0")
                .put("text", "这是一条很长的本地原文")
                .put("receiptState", "accepted")
                .put("waitReason", "WAITING_FOR_ACTIVE_TURN"),
            JSONObject()
                .put("operationId", "op-2")
                .put("reference", "P-H2")
                .put("text", "第二条排队消息")
                .put("receiptState", "queued")
                .put("waitReason", "WAITING_FOR_QUEUE_HEAD")
                .put("waitingAhead", "P-H0"),
            JSONObject()
                .put("operationId", "op-committed")
                .put("reference", "P-OLD")
                .put("text", "已落盘的消息")
                .put("receiptState", "queued")
        )
        val formal = listOf(
            MessageReconcile.MessageSig(
                id = "ag-10",
                operationId = "op-committed",
                role = "user",
                text = "已落盘的消息",
                attachmentIds = emptyList(),
                isLocalOptimistic = false
            )
        )

        val result = QueuedOperationsLogic.buildQueuedList(
            localPending = local,
            serverPending = server,
            formalSigs = formal,
            hasAuthoritativeServerList = true
        )

        assertEquals(2, result.size)
        assertEquals("op-1", result[0].operationId)
        assertEquals("这是一条很长的本地原文内容，超过服务端预览截断长度", result[0].text)
        assertEquals("等待本轮结束", result[0].waitReasonLabel())
        assertEquals("op-2", result[1].operationId)
        assertEquals("排在 P-H0 后", result[1].waitReasonLabel())
    }

    @Test
    fun buildQueuedList_localHydrationSurvivesReenterBeforeNetwork() {
        val now = 1_795_800_000_000L
        val local = listOf(
            JSONObject()
                .put("operationId", "op-q1")
                .put("reference", "P-GW")
                .put("text", "切出再切回仍应显示的排队消息")
                .put("status", "queued")
                .put("receiptState", "queued")
                .put("timestampMs", now - 20_000L)
        )

        val result = QueuedOperationsLogic.buildQueuedList(
            localPending = local,
            serverPending = emptyList(),
            formalSigs = emptyList(),
            hasAuthoritativeServerList = false,
            nowMs = now
        )

        assertEquals(1, result.size)
        assertEquals("P-GW", result[0].reference)
        assertEquals("切出再切回仍应显示的排队消息", result[0].text)
    }

    @Test
    fun pruneCommittedUserMessage_clearsMatchingQueuedItem() {
        val existing = listOf(
            QueuedOperationItem(operationId = "op-1", reference = "P-1", text = "继续执行任务"),
            QueuedOperationItem(operationId = "op-2", reference = "P-2", text = "下一条任务")
        )
        val after = QueuedOperationsLogic.pruneCommittedUserMessage(
            existing = existing,
            incomingOperationId = "",
            incomingText = "继续执行任务"
        )
        assertEquals(1, after.size)
        assertEquals("op-2", after[0].operationId)
        assertTrue(QueuedOperationsLogic.removeQueuedItem(after, "op-2").isEmpty())
    }

    @Test
    fun isQueuedWaitState_distinguishesQueuedFromSendingUncertainAndTerminal() {
        assertTrue(QueuedOperationsLogic.isQueuedWaitState("queued", "queued"))
        assertTrue(QueuedOperationsLogic.isQueuedWaitState("accepted", ""))
        assertTrue(QueuedOperationsLogic.isQueuedWaitState("sending", "accepted"))
        assertFalse(QueuedOperationsLogic.isQueuedWaitState("sending", "sending"))
        assertFalse(QueuedOperationsLogic.isQueuedWaitState("uncertain", "uncertain"))
        assertFalse(QueuedOperationsLogic.isQueuedWaitState("completed", "completed"))
        assertFalse(QueuedOperationsLogic.isQueuedWaitState("cancelled", "cancelled"))
        assertFalse(QueuedOperationsLogic.isQueuedWaitState("rejected", "rejected"))
    }

    @Test
    fun upsertQueuedItem_preservesOrderAndUpdatesInPlace() {
        val first = QueuedOperationItem(operationId = "op-1", reference = "P-1", text = "第一条", waitReason = "WAITING_FOR_ACTIVE_TURN")
        val second = QueuedOperationItem(operationId = "op-2", reference = "P-2", text = "第二条", waitReason = "WAITING_FOR_QUEUE_HEAD", waitingAhead = "P-1")
        val list1 = QueuedOperationsLogic.upsertQueuedItem(emptyList(), first)
        val list2 = QueuedOperationsLogic.upsertQueuedItem(list1, second)
        val updatedFirst = first.copy(waitReason = "WAITING_FOR_NATIVE_CONFIRMATION", receiptState = "accepted")
        val list3 = QueuedOperationsLogic.upsertQueuedItem(list2, updatedFirst)

        assertEquals(2, list3.size)
        assertEquals("op-1", list3[0].operationId)
        assertEquals("等待平台确认", list3[0].waitReasonLabel())
        assertEquals("op-2", list3[1].operationId)
    }

    @Test
    fun buildQueuedList_authoritativeExcludesNonQueuedServerOpsAndFallsBackLocalRef() {
        val local = listOf(
            JSONObject()
                .put("operationId", "op-q1")
                .put("reference", "P-LOCAL")
                .put("text", "完整本地正文")
                .put("status", "queued")
                .put("receiptState", "queued")
        )
        val server = listOf(
            JSONObject()
                .put("operationId", "op-q1")
                .put("text", "截断")
                .put("receiptState", "queued"),
            JSONObject()
                .put("operationId", "op-uncertain")
                .put("text", "待核对消息")
                .put("receiptState", "uncertain")
        )
        val result = QueuedOperationsLogic.buildQueuedList(
            localPending = local,
            serverPending = server,
            formalSigs = emptyList(),
            hasAuthoritativeServerList = true
        )
        assertEquals(1, result.size)
        assertEquals("op-q1", result[0].operationId)
        assertEquals("P-LOCAL", result[0].reference)
        assertEquals("完整本地正文", result[0].text)
    }

    @Test
    fun buildQueuedList_localHydrationParsesIsoCreatedAtWhenTimestampMsMissing() {
        val nowIso = PocketModels.nowIsoUtc()
        val local = listOf(
            JSONObject()
                .put("operationId", "op-iso")
                .put("reference", "P-ISO")
                .put("text", "通过 createdAt 保留的排队消息")
                .put("status", "queued")
                .put("receiptState", "queued")
                .put("createdAt", nowIso),
            JSONObject()
                .put("operationId", "op-sending")
                .put("text", "仍在发送中")
                .put("status", "sending")
                .put("receiptState", "sending")
                .put("createdAt", nowIso)
        )
        val result = QueuedOperationsLogic.buildQueuedList(
            localPending = local,
            serverPending = emptyList(),
            formalSigs = emptyList(),
            hasAuthoritativeServerList = false
        )
        assertEquals(1, result.size)
        assertEquals("op-iso", result[0].operationId)
        assertEquals("通过 createdAt 保留的排队消息", result[0].text)
    }

    @Test
    fun pruneCommittedUserMessage_matchesByOperationIdEvenWhenTextDiffers() {
        val existing = listOf(
            QueuedOperationItem(operationId = "op-1", reference = "P-1", text = "旧草稿文本"),
            QueuedOperationItem(operationId = "op-2", reference = "P-2", text = "第二条")
        )
        val after = QueuedOperationsLogic.pruneCommittedUserMessage(
            existing = existing,
            incomingOperationId = "op-1",
            incomingText = "桌面端改写后的文本"
        )
        assertEquals(1, after.size)
        assertEquals("op-2", after[0].operationId)
    }

    @Test
    fun fromJson_parsesPerItemCanCancelAndCanPromoteAndKeepsNullForLegacyGateway() {
        val modern = QueuedOperationsLogic.fromJson(
            JSONObject()
                .put("operationId", "op-modern")
                .put("reference", "P-M1")
                .put("text", "支持插发和撤销")
                .put("receiptState", "queued")
                .put("canCancel", true)
                .put("canPromote", false)
        )!!
        assertEquals(true, modern.canCancel)
        assertEquals(false, modern.canPromote)

        val legacy = QueuedOperationsLogic.fromJson(
            JSONObject()
                .put("operationId", "op-legacy")
                .put("reference", "P-L1")
                .put("text", "老网关未下发能力字段")
                .put("receiptState", "queued")
        )!!
        assertEquals(null, legacy.canCancel)
        assertEquals(null, legacy.canPromote)

        val explicitNulls = QueuedOperationsLogic.fromJson(
            JSONObject()
                .put("operationId", "op-nulls")
                .put("text", "显式 null")
                .put("canCancel", JSONObject.NULL)
                .put("canPromote", JSONObject.NULL)
        )!!
        assertEquals(null, explicitNulls.canCancel)
        assertEquals(null, explicitNulls.canPromote)
    }

    @Test
    fun resolveItemActions_honorsServerPerItemFlagsAndLegacyFallback() {
        val legacyItem = QueuedOperationItem(
            operationId = "op-legacy",
            text = "老网关条目",
            receiptState = "queued",
            waitReason = "WAITING_FOR_ACTIVE_TURN"
        )
        // Legacy gateway: falls back to session canCancelQueued & supportsSteer
        val legacyFull = QueuedOperationsLogic.resolveItemActions(
            item = legacyItem,
            canCancelQueued = true,
            supportsSteer = true,
            writable = true,
            online = true
        )
        assertTrue(legacyFull.canPromote)
        assertTrue(legacyFull.canEdit)
        assertTrue(legacyFull.canCancel)
        assertFalse(legacyFull.showPollReceipt)

        // Legacy gateway without steer: edit + cancel enabled, promote hidden, no noisy poll button
        val legacyNoSteer = QueuedOperationsLogic.resolveItemActions(
            item = legacyItem,
            canCancelQueued = true,
            supportsSteer = false,
            writable = true,
            online = true
        )
        assertFalse(legacyNoSteer.canPromote)
        assertTrue(legacyNoSteer.canEdit)
        assertTrue(legacyNoSteer.canCancel)
        assertFalse(legacyNoSteer.showPollReceipt)

        // Legacy gateway without cancelQueued: falls back to poll receipt only
        val legacyNoCancel = QueuedOperationsLogic.resolveItemActions(
            item = legacyItem,
            canCancelQueued = false,
            supportsSteer = true,
            writable = true,
            online = true
        )
        assertFalse(legacyNoCancel.canPromote)
        assertFalse(legacyNoCancel.canEdit)
        assertFalse(legacyNoCancel.canCancel)
        assertTrue(legacyNoCancel.showPollReceipt)

        // Modern gateway overrides session defaults (server says canCancel=true, canPromote=false)
        val serverDeniedPromote = legacyItem.copy(canCancel = true, canPromote = false)
        val modernMixed = QueuedOperationsLogic.resolveItemActions(
            item = serverDeniedPromote,
            canCancelQueued = false,
            supportsSteer = true,
            writable = true,
            online = true
        )
        assertFalse(modernMixed.canPromote)
        assertTrue(modernMixed.canEdit)
        assertTrue(modernMixed.canCancel)
        assertFalse(modernMixed.showPollReceipt)

        // Modern gateway explicitly allows promote even when session fallback flags are false
        val serverAllowedBoth = legacyItem.copy(canCancel = true, canPromote = true)
        val modernAllowed = QueuedOperationsLogic.resolveItemActions(
            item = serverAllowedBoth,
            canCancelQueued = false,
            supportsSteer = false,
            writable = true,
            online = true
        )
        assertTrue(modernAllowed.canPromote)
        assertTrue(modernAllowed.canEdit)
        assertTrue(modernAllowed.canCancel)
        assertFalse(modernAllowed.showPollReceipt)

        // Offline or read-only disables all mutating controls
        val offline = QueuedOperationsLogic.resolveItemActions(
            item = serverAllowedBoth,
            canCancelQueued = true,
            supportsSteer = true,
            writable = true,
            online = false
        )
        assertFalse(offline.canPromote)
        assertFalse(offline.canEdit)
        assertFalse(offline.canCancel)
        assertFalse(offline.showPollReceipt)
        assertFalse(offline.hasPrimaryActions)

        val readOnly = QueuedOperationsLogic.resolveItemActions(
            item = serverAllowedBoth,
            canCancelQueued = true,
            supportsSteer = true,
            writable = false,
            online = true
        )
        assertFalse(readOnly.canPromote)
        assertFalse(readOnly.canEdit)
        assertFalse(readOnly.canCancel)
        assertFalse(readOnly.showPollReceipt)

        // Pending native confirmation or uncertain state surfaces poll receipt alongside actions
        val confirmingItem = serverAllowedBoth.copy(waitReason = "WAITING_FOR_NATIVE_CONFIRMATION")
        val confirming = QueuedOperationsLogic.resolveItemActions(
            item = confirmingItem,
            canCancelQueued = true,
            supportsSteer = true,
            writable = true,
            online = true
        )
        assertTrue(confirming.canPromote)
        assertTrue(confirming.showPollReceipt)
    }

    @Test
    fun buildQueuedList_preservesServerCanCancelAndCanPromoteFields() {
        val server = listOf(
            JSONObject()
                .put("operationId", "op-1")
                .put("reference", "P-A1")
                .put("text", "第一条")
                .put("receiptState", "queued")
                .put("canCancel", true)
                .put("canPromote", true),
            JSONObject()
                .put("operationId", "op-2")
                .put("reference", "P-A2")
                .put("text", "第二条")
                .put("receiptState", "queued")
                .put("canCancel", false)
                .put("canPromote", false)
        )
        val result = QueuedOperationsLogic.buildQueuedList(
            localPending = emptyList(),
            serverPending = server,
            formalSigs = emptyList(),
            hasAuthoritativeServerList = true
        )
        assertEquals(2, result.size)
        assertEquals(true, result[0].canCancel)
        assertEquals(true, result[0].canPromote)
        assertEquals(false, result[1].canCancel)
        assertEquals(false, result[1].canPromote)
    }

    @Test
    fun queueActionProtocol_buildsPromoteCancelRequestsAndParsesPromoteOutcomes() {
        val promoteBody = SessionSendController.buildQueueActionRequestBody("act-1", "op-q1", "promote")
        assertEquals("act-1", promoteBody.getString("operationId"))
        assertEquals("act-1", promoteBody.getString("clientOpId"))
        val qa = promoteBody.getJSONObject("queueAction")
        assertEquals("op-q1", qa.getString("operationId"))
        assertEquals("promote", qa.getString("action"))

        // Happy path promote response
        val okRes = JSONObject()
            .put("ok", true)
            .put("operation", JSONObject().put("operationId", "op-q1").put("receiptState", "cancelled"))
            .put(
                "promoted",
                JSONObject()
                    .put("operationId", "op-promoted-1")
                    .put("messageId", "msg-99")
                    .put("receiptState", "applied")
                    .put("reference", "P-NOW")
                    .put("text", "立刻发送这条")
            )
        val okOutcome = SessionSendController.parsePromoteResponse(okRes, fallbackText = "旧文本", fallbackActionOpId = "act-1")
        assertTrue(okOutcome.succeeded)
        assertTrue(okOutcome.operationCancelled)
        assertEquals("op-promoted-1", okOutcome.promotedOperationId)
        assertEquals("msg-99", okOutcome.promotedMessageId)
        assertEquals("applied", okOutcome.promotedState)
        assertEquals("立刻发送这条", okOutcome.promotedText)

        // Partial failure: old queued item cancelled, promoted rejected, recalledInput provided to avoid data loss
        val partialFailRes = JSONObject()
            .put("ok", false)
            .put("operation", JSONObject().put("operationId", "op-q1").put("receiptState", "cancelled"))
            .put("promoted", JSONObject().put("ok", false).put("receiptState", "rejected").put("error", "TURN_CHANGED"))
            .put("recalledInput", JSONObject().put("text", "别丢掉我的字"))
        val failOutcome = SessionSendController.parsePromoteResponse(partialFailRes, fallbackText = "备选", fallbackActionOpId = "act-2")
        assertFalse(failOutcome.succeeded)
        assertTrue(failOutcome.operationCancelled)
        assertEquals("别丢掉我的字", failOutcome.recalledInput?.text)

        // 409 QUEUE_ACTION_CONFLICT detection
        val conflictErr = PocketHttp.ApiError(
            409,
            JSONObject().put("code", "QUEUE_ACTION_CONFLICT").put("message", "already started")
        )
        assertTrue(SessionSendController.isQueueActionConflict(conflictErr))

        // ApiError carrying cancelled operation + recalledInput recovery
        val recoveryErr = PocketHttp.ApiError(
            502,
            JSONObject()
                .put("code", "PROMOTE_SEND_FAILED")
                .put("message", "downstream failed")
                .put("operation", JSONObject().put("operationId", "op-q1").put("receiptState", "cancelled"))
                .put("recalledInput", JSONObject().put("text", "失败回填正文"))
        )
        val recovery = SessionSendController.parsePromoteErrorRecovery(recoveryErr, fallbackText = "备选")
        assertEquals("失败回填正文", recovery?.recalledText)
    }

    @Test
    fun cancelAndPromoteListTransitions_removeTargetWithoutAffectingRemainingItems() {
        val initial = listOf(
            QueuedOperationItem(operationId = "op-1", reference = "P-1", text = "第一条", canCancel = true, canPromote = true),
            QueuedOperationItem(operationId = "op-2", reference = "P-2", text = "第二条", canCancel = true, canPromote = false),
            QueuedOperationItem(operationId = "op-3", reference = "P-3", text = "第三条", canCancel = false, canPromote = false)
        )
        val afterPromote = QueuedOperationsLogic.removeQueuedItem(initial, "op-1")
        assertEquals(listOf("op-2", "op-3"), afterPromote.map { it.operationId })

        val afterCancelOnly = QueuedOperationsLogic.removeQueuedItem(afterPromote, "op-2")
        assertEquals(listOf("op-3"), afterCancelOnly.map { it.operationId })
        assertEquals(false, afterCancelOnly[0].canCancel)
    }

    @Test
    fun fromJson_parsesTextTruncatedFlag() {
        val truncated = QueuedOperationsLogic.fromJson(
            JSONObject()
                .put("operationId", "op-trunc")
                .put("reference", "P-N4")
                .put("text", "a".repeat(600))
                .put("textTruncated", true)
                .put("receiptState", "queued")
        )!!
        assertTrue(truncated.textTruncated)

        val untruncated = QueuedOperationsLogic.fromJson(
            JSONObject()
                .put("operationId", "op-short")
                .put("text", "短消息")
                .put("receiptState", "queued")
        )!!
        assertFalse(untruncated.textTruncated)
    }

    @Test
    fun buildQueuedList_excludes600CharTruncatedPendingMatching900CharFormalAndPreservesSecondCopy() {
        val fullPrompt = "Wave8 Gateway 派发任务：" + "详细约束与验收标准。".repeat(90)
        assertTrue(fullPrompt.length > 900)
        val truncated600 = fullPrompt.take(600)

        val formal1 = MessageReconcile.MessageSig(
            id = "codex-msg-1",
            operationId = "",
            role = "user",
            text = fullPrompt,
            attachmentIds = emptyList(),
            isLocalOptimistic = false,
            timestampMs = PocketModels.parseIsoMs("2026-11-28T09:00:05Z")
        )
        val srv1 = JSONObject()
            .put("id", "op-n4")
            .put("operationId", "op-n4")
            .put("reference", "P-N4")
            .put("receiptState", "queued")
            .put("text", truncated600)
            .put("textTruncated", true)
            .put("createdAt", "2026-11-28T09:00:00Z")

        // Exact P-N5 first-open scenario: 1 formal 900-char bubble + 1 truncated 600-char pending -> tray must be empty
        val firstOpenResult = QueuedOperationsLogic.buildQueuedList(
            localPending = emptyList(),
            serverPending = listOf(srv1),
            formalSigs = listOf(formal1),
            hasAuthoritativeServerList = true
        )
        assertTrue(firstOpenResult.isEmpty())

        // Duplicate/multi-send safety: 2 identical >600-char queued items + only 1 formal -> 1st excluded, 2nd stays queued
        val srv2 = JSONObject()
            .put("id", "op-n5")
            .put("operationId", "op-n5")
            .put("reference", "P-N5")
            .put("receiptState", "queued")
            .put("text", truncated600)
            .put("textTruncated", true)
            .put("createdAt", "2026-11-28T09:00:02Z")

        val multiSendResult = QueuedOperationsLogic.buildQueuedList(
            localPending = emptyList(),
            serverPending = listOf(srv1, srv2),
            formalSigs = listOf(formal1),
            hasAuthoritativeServerList = true
        )
        assertEquals(1, multiSendResult.size)
        assertEquals("op-n5", multiSendResult[0].operationId)
        assertTrue(multiSendResult[0].textTruncated)
    }

    @Test
    fun pruneCommittedByFormalMessage_clearsIdLessCodexEchoForFullAndTruncatedText() {
        val fullPrompt = "Codex 子代理执行清单：" + "检查并验证所有边界情况。".repeat(80)
        val truncated600 = fullPrompt.take(600)

        // 1. 600-char truncated queued item cleared by ID-less 900-char SSE formal user message
        val qTrunc = QueuedOperationItem(
            operationId = "op-n4",
            reference = "P-N4",
            text = truncated600,
            createdAt = "2026-11-28T09:00:00Z",
            textTruncated = true
        )
        val qOther = QueuedOperationItem(
            operationId = "op-other",
            reference = "P-N6",
            text = "另一条还在排队的指令",
            createdAt = "2026-11-28T09:00:04Z"
        )
        val formalLong = MessageReconcile.MessageSig(
            id = "codex-sse-1",
            operationId = "",
            role = "user",
            text = fullPrompt,
            attachmentIds = emptyList(),
            isLocalOptimistic = false,
            timestampMs = PocketModels.parseIsoMs("2026-11-28T09:00:05Z")
        )
        val afterTrunc = QueuedOperationsLogic.pruneCommittedByFormalMessage(
            existing = listOf(qTrunc, qOther),
            formalSig = formalLong,
            allFormalSigs = listOf(formalLong)
        )
        assertEquals(listOf("op-other"), afterTrunc.map { it.operationId })

        // 2. Full short text ID-less SSE formal user message arriving 2 minutes after queueing clears ONLY 1st FIFO copy
        val qShort1 = QueuedOperationItem(
            operationId = "op-s1",
            reference = "P-S1",
            text = "继续排查",
            createdAt = "2026-11-28T09:00:00Z"
        )
        val qShort2 = QueuedOperationItem(
            operationId = "op-s2",
            reference = "P-S2",
            text = "继续排查",
            createdAt = "2026-11-28T09:00:10Z"
        )
        val formalShort = MessageReconcile.MessageSig(
            id = "codex-sse-2",
            operationId = "",
            role = "user",
            text = "继续排查",
            attachmentIds = emptyList(),
            isLocalOptimistic = false,
            timestampMs = PocketModels.parseIsoMs("2026-11-28T09:02:00Z")
        )
        val afterShort = QueuedOperationsLogic.pruneCommittedByFormalMessage(
            existing = listOf(qShort1, qShort2),
            formalSig = formalShort,
            allFormalSigs = listOf(formalShort)
        )
        assertEquals(listOf("op-s2"), afterShort.map { it.operationId })

        // 3. Two identical 600-char truncated queued items + 1 ID-less 900-char SSE formal -> preserves 2nd copy
        val qTrunc2 = qTrunc.copy(operationId = "op-n5", reference = "P-N5", createdAt = "2026-11-28T09:00:02Z")
        val afterDupTrunc = QueuedOperationsLogic.pruneCommittedByFormalMessage(
            existing = listOf(qTrunc, qTrunc2),
            formalSig = formalLong,
            allFormalSigs = listOf(formalLong)
        )
        assertEquals(listOf("op-n5"), afterDupTrunc.map { it.operationId })
    }

    @Test
    fun sseStatusPendingOperationsPayloadReconcilesAndClearsStaleQueue() {
        val emptyStatusPayload = JSONObject()
            .put("status", "running")
            .put("currentTurnId", "turn-1")
            .put("pendingOperations", org.json.JSONArray())
        val cleared = SessionStreamEventProcessor.reconcileQueuedFromStatusPayload(
            payload = emptyStatusPayload,
            localPending = listOf(
                JSONObject()
                    .put("operationId", "op-stale")
                    .put("text", "旧排队消息")
                    .put("status", "queued")
                    .put("receiptState", "queued")
            ),
            formalSigs = emptyList()
        )
        assertEquals(emptyList<QueuedOperationItem>(), cleared)

        // Status payload without pendingOperations returns null so caller keeps current tray until authoritative check
        val statusWithoutPending = JSONObject().put("status", "running").put("currentTurnId", "turn-2")
        assertEquals(
            null,
            SessionStreamEventProcessor.reconcileQueuedFromStatusPayload(
                payload = statusWithoutPending,
                localPending = emptyList(),
                formalSigs = emptyList()
            )
        )
    }

    @Test
    fun firstOpenSnapshotMetadataSyncsChatStatusActiveSessionAndTurnId() {
        val sid = "codex:worker-1"
        val initialSession = PocketModels.SessionItem().apply {
            id = sid
            agent = "codex"
            status = "idle"
        }
        val initialState = AgentPocketUiState(
            sessions = listOf(initialSession),
            activeSession = initialSession,
            chatStatus = "idle",
            currentTurnId = ""
        )

        // Case 1: GET /messages includes refreshed session with status=running & currentTurnId
        val sessionObj = JSONObject()
            .put("id", sid)
            .put("agent", "codex")
            .put("status", "running")
            .put("currentTurnId", "turn-live-1")
        val resWithSession = JSONObject().put("session", sessionObj)
        val refreshed = PocketModels.SessionItem().apply {
            id = sid
            agent = "codex"
            status = "running"
            currentTurnId = "turn-live-1"
        }
        val synced1 = applySessionSnapshotMetadata(
            st = initialState,
            sid = sid,
            res = resWithSession,
            snapshotObj = sessionObj,
            progressObj = null,
            refreshed = refreshed
        )
        assertEquals("running", synced1.chatStatus)
        assertEquals("running", synced1.activeSession?.status)
        assertEquals("running", synced1.sessions.first().status)
        assertEquals("turn-live-1", synced1.currentTurnId)

        // Case 2: GET /messages includes top-level status/currentTurnId even without session object
        val resTopLevel = JSONObject()
            .put("status", "running")
            .put("currentTurnId", "turn-top-2")
        val synced2 = applySessionSnapshotMetadata(
            st = initialState,
            sid = sid,
            res = resTopLevel,
            snapshotObj = null,
            progressObj = null,
            refreshed = null
        )
        assertEquals("running", synced2.chatStatus)
        assertEquals("running", synced2.activeSession?.status)
        assertEquals("running", synced2.sessions.first().status)
        assertEquals("turn-top-2", synced2.currentTurnId)

        // Case 3: GET /messages includes progress object with status=running & turnId even without session object
        val progressObj = JSONObject()
            .put("status", "running")
            .put("turnId", "turn-prog-3")
            .put("headline", "检查 Git 改动")
        val synced3 = applySessionSnapshotMetadata(
            st = initialState,
            sid = sid,
            res = JSONObject().put("progress", progressObj),
            snapshotObj = null,
            progressObj = progressObj,
            refreshed = null
        )
        assertEquals("running", synced3.chatStatus)
        assertEquals("running", synced3.activeSession?.status)
        assertEquals("running", synced3.sessions.first().status)
        assertEquals("turn-prog-3", synced3.currentTurnId)
    }

    @Test
    fun authoritativeIdleOrExplicitlyMissingTurnDiscardsCachedActiveTurn() {
        val sid = "codex:worker-1"
        val session = PocketModels.SessionItem().apply {
            id = sid
            agent = "codex"
            status = "running"
        }
        val state = AgentPocketUiState(
            activeSession = session, chatStatus = "running", currentTurnId = "old",
            runProgress = RunProgressModels.RunProgressSnapshot(turnId = "old")
        )
        for (status in listOf("idle", "running")) {
            val payload = JSONObject().put("status", status).put("currentTurnId", JSONObject.NULL)
            val snapshot = applySessionSnapshotMetadata(state, sid, payload, null, null, null)
            assertEquals(status, snapshot.chatStatus)
            assertEquals("", snapshot.currentTurnId)
        }
    }
}
