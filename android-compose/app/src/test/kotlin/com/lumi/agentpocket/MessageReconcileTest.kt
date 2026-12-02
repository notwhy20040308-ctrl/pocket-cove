package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MessageReconcileTest {
    private fun user(id: String, text: String, time: Long) = JSONObject()
        .put("id", id).put("role", "user").put("text", text).put("timestampMs", time)

    private fun optimistic() = user("local-op", "继续", 12_000L)
        .put("operationId", "op").put("status", "sending")

    private fun receipt(rows: MutableList<JSONObject>, local: JSONObject, ref: String, state: String = "queued") =
        SessionHistoryController.reconcileSendResponseInMemory(
            rows, listOf(QueuedOperationItem(operationId = "op")), "op", "", state, ref, local, "running", ::toMessageSig
        )

    @Test
    fun bothReceiptHeadersMatchTextWithPhoneTwoSecondsAhead() {
        val local = toMessageSig(optimistic())
        for (header in listOf("[来自手机 AgentPocket · P-KT]", "【AgentPocket P-KT】")) {
            val formal = toMessageSig(user("server", "$header\r\n继续", 10_000L))
            assertEquals("P-KT", formal.reference)
            assertEquals(0, MessageReconcile.findReplacementIndex(listOf(local), formal))
            assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal), local))
            for (skew in listOf(-5_000L, 0L, 30_000L)) {
                assertEquals(0, MessageReconcile.findReplacementIndex(listOf(local), formal.copy(timestampMs = local.timestampMs + skew)))
            }
            for (skew in listOf(-5_001L, 30_001L)) {
                assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(local), formal.copy(timestampMs = local.timestampMs + skew)))
            }
        }
    }

    @Test
    fun uniqueReferenceReplacesOnlyItsLocalSendRegardlessOfTextAndTime() {
        val local = toMessageSig(optimistic().put("reference", "P-KT"))
        val other = local.copy(id = "local-b", operationId = "b", reference = "P-KU")
        val formal = toMessageSig(user("server", "【AgentPocket P-KU】\n已编辑", 800_000L).put("reference", "P-KT"))
        assertEquals(0, MessageReconcile.findReplacementIndex(listOf(local, other), formal))
        assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(local, other.copy(reference = "P-KT")), formal))
        assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(other), formal.copy(text = other.text, timestampMs = other.timestampMs)))
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal), local, listOf(local, other)))
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(listOf(formal), local, listOf(local, other.copy(reference = "P-KT"))))
        assertEquals("", toMessageSig(user("server", "引用 【AgentPocket P-KT】", 0)).reference)
    }

    @Test
    fun lateHttpReceiptKeepsTheFormalRowByReferenceOperationOrText() {
        for (formal in listOf(
            user("desktop", "【AgentPocket P-KT】\n已编辑", 0),
            user("desktop", "已编辑", 0).put("operationId", "op"),
            user("desktop", "[来自手机 AgentPocket · P-KT]\n继续", 10_000)
        )) {
            for (withLocal in listOf(false, true)) {
                val local = optimistic()
                val rows = mutableListOf<JSONObject>()
                if (withLocal) rows.add(local)
                rows.add(formal)
                val ref = if (formal.optString("text").endsWith("继续")) "" else "P-KT"
                val result = receipt(rows, local, ref)
                assertEquals(listOf(formal), rows)
                assertEquals("desktop", formal.getString("id"))
                assertEquals("completed", result.persistedState)
                assertTrue(result.queuedOperations.isEmpty())
            }
        }
    }

    @Test
    fun steerStaysInlineAcrossBusyReceiptsAndQueueRebuilds() {
        for (field in listOf("mode", "requestedMode")) {
            for (state in listOf("queued", "accepted", "applied")) {
                val local = optimistic().put(field, "steer").put("waitReason", "WAITING_FOR_ACTIVE_TURN")
                    .put("waitingAhead", "P-KS")
                val rows = mutableListOf(local)
                val result = receipt(rows, local, "P-KT", state)
                assertFalse(result.movedToQueuedTray)
                assertTrue(result.queuedOperations.isEmpty())
                assertEquals(listOf(local), rows)
                val server = JSONObject().put("operationId", "op").put("receiptState", state)
                assertTrue(buildHistoryQueuedList(listOf(local), listOf(server), emptyList(), true).isEmpty())
                local.put("timestampMs", System.currentTimeMillis())
                assertTrue(buildHistoryQueuedList(listOf(local), emptyList(), emptyList(), false).isEmpty())
            }
        }
    }

    @Test
    fun olderQueuedReceiptCannotReturnAppliedOperationToTray() {
        val local = optimistic().put("mode", "queue").put("receiptState", "applied")
        val rows = mutableListOf(local)
        val result = receipt(rows, local, "P-KT")
        assertFalse(result.movedToQueuedTray)
        assertEquals("applied", result.persistedState)
        assertEquals("applied", local.getString("receiptState"))
        assertEquals(listOf(local), rows)
    }

    @Test
    fun truncatedPendingMatchesLongFormalPromptAndPreservesSecondIdenticalCopy() {
        val longPrompt = buildString {
            append("Wave8 Gateway 任务派发：请检查并修复所有异常路径。\n")
            repeat(30) { idx ->
                append("步骤${idx + 1}：核对 Codex 会话首次打开时的排队托盘与实时状态同步逻辑。\n")
            }
        }
        assertTrue("Prompt should exceed 600 chars", longPrompt.length > 800)
        val truncated600 = longPrompt.take(600)

        val formal1 = MessageReconcile.MessageSig(
            id = "codex-u-1",
            operationId = "",
            role = "user",
            text = longPrompt,
            attachmentIds = emptyList(),
            isLocalOptimistic = false,
            timestampMs = 1_005_000L
        )
        val pending1 = MessageReconcile.MessageSig(
            id = "pending-op-n4",
            operationId = "op-n4",
            role = "user",
            text = truncated600,
            attachmentIds = emptyList(),
            isLocalOptimistic = true,
            timestampMs = 1_000_000L,
            reference = "P-N4",
            textTruncated = true
        )

        // Single 600-char truncated pending matches 900-char ID-less formal user bubble
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1), pending1))

        // Legacy gateway without textTruncated flag still matches via >=200-char prefix fallback
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1), pending1.copy(textTruncated = false)))

        // CRLF vs LF line endings still match cleanly
        assertTrue(
            MessageReconcile.isPendingAlreadyCommitted(
                listOf(formal1),
                pending1.copy(text = truncated600.replace("\n", "\r\n"))
            )
        )

        // Duplicate/multi-send count safety: 2 identical >600-char queued ops + only 1 formal -> 1st committed, 2nd stays queued
        val pending2 = pending1.copy(
            id = "pending-op-n5",
            operationId = "op-n5",
            reference = "P-N5",
            timestampMs = 1_002_000L
        )
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1), pending1, listOf(pending1, pending2)))
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1), pending2, listOf(pending1, pending2)))

        // Once 2nd identical formal lands, 2nd pending is also recognized as committed
        val formal2 = formal1.copy(id = "codex-u-2", timestampMs = 1_020_000L)
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1, formal2), pending2, listOf(pending1, pending2)))

        // A genuinely later identical send created after formal1 was already committed must NOT match formal1
        val laterPending = pending2.copy(timestampMs = formal1.timestampMs + 15_000L)
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(listOf(formal1), laterPending))
    }
}
