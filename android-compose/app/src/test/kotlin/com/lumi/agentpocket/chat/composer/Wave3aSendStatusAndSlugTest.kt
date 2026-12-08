package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave3aSendStatusAndSlugTest {

    private fun sigOf(msg: JSONObject): MessageReconcile.MessageSig {
        val id = msg.optString("id", "")
        val opId = msg.optString("operationId", msg.optString("clientOpId", ""))
        val role = msg.optString("role", "assistant")
        val text = PocketModels.cleanMessageText(msg.optString("text", ""))
        val status = msg.optString("status", "")
        val receipt = msg.optString("receiptState", "")
        return MessageReconcile.MessageSig(
            id = id,
            operationId = opId,
            role = role,
            text = text,
            attachmentIds = emptyList(),
            isLocalOptimistic = MessageReconcile.isLocalOptimistic(id, opId, status, receipt),
            timestampMs = msg.optLong("timestampMs").takeIf { it > 0L } ?: PocketModels.parseIsoMs(msg.optString("createdAt")),
            precedingMessageId = msg.optString("precedingMessageId")
        )
    }

    // ---- ISS-074: Idle send stays visible in activeMessages; busy/waiting send moves to QueuedOperationsTray ----

    @Test
    fun iss074_idleSendWithQueuedReceiptStaysInActiveMessagesAndReconcilesOnFormalArrival() {
        val nowMs = 1_795_838_000_000L
        val messages = mutableListOf(
            JSONObject()
                .put("id", "srv-a-1")
                .put("role", "assistant")
                .put("text", "上一轮回复")
                .put("status", "final")
                .put("timestampMs", nowMs - 10_000L)
        )
        val optimistic = JSONObject()
            .put("id", "local-op-idle-1")
            .put("operationId", "op-idle-1")
            .put("precedingMessageId", "srv-a-1")
            .put("role", "user")
            .put("text", "请帮我检查 AI Studio 模型显示")
            .put("status", "sending")
            .put("receiptState", "sending")
            .put("timestampMs", nowMs)
        messages.add(optimistic)

        val outcome = SessionHistoryController.reconcileSendResponseInMemory(
            messages = messages,
            queuedOperations = emptyList(),
            opId = "op-idle-1",
            realId = "local-op-idle-1",
            rState = "queued",
            serverRef = "P-91",
            optimistic = optimistic,
            chatStatusAtSend = "idle",
            sigOf = ::sigOf
        )

        assertFalse(outcome.movedToQueuedTray)
        assertTrue(outcome.queuedOperations.isEmpty())
        assertEquals(2, messages.size)
        assertEquals("local-op-idle-1", messages[1].optString("id"))
        assertEquals("queued", messages[1].optString("receiptState"))
        assertTrue(messages[1].optBoolean("keepInStream", false))

        // Formal user message arrives later via SSE -> replaces optimistic bubble seamlessly without duplicate
        val formalUser = JSONObject()
            .put("id", "aistudio-turn-2")
            .put("role", "user")
            .put("text", "请帮我检查 AI Studio 模型显示")
            .put("status", "final")
            .put("timestampMs", nowMs + 1_200L)
        val replaceIdx = MessageReconcile.findReplacementIndex(messages.map(::sigOf), sigOf(formalUser))
        assertEquals(1, replaceIdx)
        messages[replaceIdx] = formalUser
        assertEquals(2, messages.size)
        assertEquals("aistudio-turn-2", messages[1].optString("id"))
    }

    @Test
    fun iss074_busySessionOrExplicitWaitingAheadMovesQueuedMessageIntoTray() {
        val optimisticBusy = JSONObject()
            .put("id", "local-op-busy-1")
            .put("operationId", "op-busy-1")
            .put("role", "user")
            .put("text", "等这轮结束后帮我跑测试")
            .put("status", "sending")
            .put("receiptState", "sending")
        val messagesBusy = mutableListOf(optimisticBusy)

        val busyOutcome = SessionHistoryController.reconcileSendResponseInMemory(
            messages = messagesBusy,
            queuedOperations = emptyList(),
            opId = "op-busy-1",
            realId = "local-op-busy-1",
            rState = "queued",
            serverRef = "P-92",
            optimistic = optimisticBusy,
            chatStatusAtSend = "running",
            sigOf = ::sigOf
        )

        assertTrue(busyOutcome.movedToQueuedTray)
        assertTrue(messagesBusy.isEmpty())
        assertEquals(1, busyOutcome.queuedOperations.size)
        assertEquals("op-busy-1", busyOutcome.queuedOperations[0].operationId)
        assertEquals("P-92", busyOutcome.queuedOperations[0].reference)
        assertFalse(optimisticBusy.optBoolean("keepInStream", true))

        // Even if local chatStatus appeared idle, explicit waitingAhead / WAITING_FOR_ACTIVE_TURN moves to tray
        val optimisticRace = JSONObject()
            .put("id", "local-op-race-1")
            .put("operationId", "op-race-1")
            .put("role", "user")
            .put("text", "桌面刚好抢先启动了上一轮")
            .put("waitReason", "WAITING_FOR_ACTIVE_TURN")
            .put("waitingAhead", "P-90")
            .put("status", "sending")
            .put("receiptState", "sending")
        val messagesRace = mutableListOf(optimisticRace)

        val raceOutcome = SessionHistoryController.reconcileSendResponseInMemory(
            messages = messagesRace,
            queuedOperations = emptyList(),
            opId = "op-race-1",
            realId = "local-op-race-1",
            rState = "queued",
            serverRef = "P-93",
            optimistic = optimisticRace,
            chatStatusAtSend = "idle",
            sigOf = ::sigOf
        )

        assertTrue(raceOutcome.movedToQueuedTray)
        assertTrue(messagesRace.isEmpty())
        assertEquals(1, raceOutcome.queuedOperations.size)
        assertEquals("P-90", raceOutcome.queuedOperations[0].waitingAhead)
    }

    @Test
    fun iss074_shouldMoveToQueuedTrayDecisionMatrixAndAppliedRemoval() {
        assertFalse(SessionHistoryController.shouldMoveToQueuedTray("queued", "idle"))
        assertFalse(SessionHistoryController.shouldMoveToQueuedTray("accepted", "unknown"))
        assertFalse(SessionHistoryController.shouldMoveToQueuedTray("applied", "running"))
        assertFalse(SessionHistoryController.shouldMoveToQueuedTray("queued", "idle", waitReason = "WAITING_FOR_NATIVE_CONFIRMATION"))

        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("queued", "running"))
        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("queued", "streaming"))
        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("accepted", "waiting"))
        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("queued", "idle", waitingAhead = "P-10"))
        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("queued", "idle", waitReason = "WAITING_FOR_ACTIVE_TURN"))
        assertTrue(SessionHistoryController.shouldMoveToQueuedTray("queued", "idle", waitReason = "WAITING_FOR_QUEUE_HEAD"))

        // When receipt advances to applied, remove from queuedOperations and keep inline in activeMessages
        val optimistic = JSONObject()
            .put("id", "local-op-steer")
            .put("operationId", "op-steer")
            .put("role", "user")
            .put("text", "插队补充要求")
            .put("status", "sending")
        val messages = mutableListOf(optimistic)
        val existingTray = listOf(QueuedOperationItem(operationId = "op-steer", text = "插队补充要求"))
        val outcome = SessionHistoryController.reconcileSendResponseInMemory(
            messages = messages,
            queuedOperations = existingTray,
            opId = "op-steer",
            realId = "local-op-steer",
            rState = "applied",
            serverRef = "P-94",
            optimistic = optimistic,
            chatStatusAtSend = "running",
            sigOf = ::sigOf
        )
        assertFalse(outcome.movedToQueuedTray)
        assertEquals(1, messages.size)
        assertTrue(outcome.queuedOperations.isEmpty())
    }

    // ---- ISS-076: Derived display status for idle parent sessions with subagents or background tasks ----

    @Test
    fun iss076_resolvesAllFiveDisplayStatesAndEnforcesPriorityWithoutMutatingProtocolIdle() {
        val idleColor = Color.Gray

        // 1. RUNNING wins over everything (including subagents & backgroundActive)
        val running = SessionDisplayStatusResolver.resolve("running", activeSubagentCount = 3, backgroundActive = true)
        assertEquals(SessionDisplayKind.RUNNING, running.kind)
        assertEquals("运行中", running.directoryLabel)
        assertEquals("运行中", running.topBarLabel)
        assertEquals(SessionDisplayStatusResolver.RunningLight, SessionDisplayStatusResolver.accentColor(running, night = false, idleColor = idleColor))
        assertEquals(SessionDisplayStatusResolver.RunningDark, SessionDisplayStatusResolver.accentColor(running, night = true, idleColor = idleColor))

        val streaming = SessionDisplayStatusResolver.resolve("streaming", activeSubagentCount = 1, backgroundActive = true)
        assertEquals(SessionDisplayKind.RUNNING, streaming.kind)

        // 2. WAITING wins over idle background states
        val waiting = SessionDisplayStatusResolver.resolve("waiting", activeSubagentCount = 2, backgroundActive = true)
        assertEquals(SessionDisplayKind.WAITING, waiting.kind)
        assertEquals("等待中", waiting.directoryLabel)
        assertEquals("等待中", waiting.topBarLabel)
        assertEquals(SessionDisplayStatusResolver.WaitingLight, SessionDisplayStatusResolver.accentColor(waiting, night = false, idleColor = idleColor))
        assertEquals(SessionDisplayStatusResolver.WaitingDark, SessionDisplayStatusResolver.accentColor(waiting, night = true, idleColor = idleColor))

        // 3. SUBAGENT_ACTIVE takes priority over BACKGROUND_ACTIVE when protocol status is idle
        val subagent = SessionDisplayStatusResolver.resolve("idle", activeSubagentCount = 2, backgroundActive = true)
        assertEquals(SessionDisplayKind.SUBAGENT_ACTIVE, subagent.kind)
        assertEquals("子代理运行中", subagent.directoryLabel)
        assertEquals("空闲 · 2 子代理", subagent.topBarLabel)
        assertTrue(subagent.isBackgroundDerived)
        assertTrue(subagent.hasActiveIndicator)
        assertFalse(subagent.isPrimaryActive)
        assertEquals(SessionDisplayStatusResolver.BackgroundActiveLight, SessionDisplayStatusResolver.accentColor(subagent, night = false, idleColor = idleColor))
        assertEquals(SessionDisplayStatusResolver.BackgroundActiveDark, SessionDisplayStatusResolver.accentColor(subagent, night = true, idleColor = idleColor))

        // 4. BACKGROUND_ACTIVE when idle, no active subagents, and backgroundActive == true
        val bg = SessionDisplayStatusResolver.resolve("idle", activeSubagentCount = 0, backgroundActive = true)
        assertEquals(SessionDisplayKind.BACKGROUND_ACTIVE, bg.kind)
        assertEquals("后台任务中", bg.directoryLabel)
        assertEquals("空闲 · 后台任务", bg.topBarLabel)
        assertTrue(bg.isBackgroundDerived)
        assertTrue(bg.hasActiveIndicator)

        // 5. Pure IDLE
        val idle = SessionDisplayStatusResolver.resolve("idle", activeSubagentCount = 0, backgroundActive = false)
        assertEquals(SessionDisplayKind.IDLE, idle.kind)
        assertEquals("空闲", idle.directoryLabel)
        assertEquals("空闲", idle.topBarLabel)
        assertFalse(idle.hasActiveIndicator)
        assertEquals(idleColor, SessionDisplayStatusResolver.accentColor(idle, night = false, idleColor = idleColor))

        // Protocol idle remains strictly idle for stop/send capability gating
        assertEquals(
            SessionCapabilities.StopAction.NONE,
            SessionCapabilities.resolveStopAction(listOf("send", "interruptTurn", "emergencyStop"), "idle")
        )
    }

    @Test
    fun iss076_parsesExtensionsBackgroundActiveAndSyncsThroughStatusUpdateToSessionProjection() {
        val rawSession = JSONObject()
            .put("id", "codex:parent-1")
            .put("agent", "codex")
            .put("title", "主控会话")
            .put("status", "idle")
            .put("subagentCount", 3)
            .put("activeSubagentCount", 0)
            .put("extensions", JSONObject().put("backgroundActive", true))

        val parsed = PocketModels.SessionItem().apply {
            id = rawSession.optString("id")
            agent = rawSession.optString("agent")
            displayTitle = rawSession.optString("title")
            status = rawSession.optString("status")
            raw = rawSession
            PocketModels.parseSubagentCounts(rawSession, this)
            PocketModels.parseSessionExtensions(rawSession, this)
        }
        assertEquals("idle", parsed.status)
        assertTrue(parsed.backgroundActive)
        assertTrue(parsed.forTheme().backgroundActive)

        // SSE status.extensions clears backgroundActive and raises activeSubagentCount
        val updated = parsed.withStatusUpdate("idle", null, false, 2, null)
        assertEquals("idle", updated.status)
        assertFalse(updated.backgroundActive)
        assertEquals(2, updated.activeSubagentCount)
        assertEquals(3, updated.subagentCount)
        val proj = updated.forTheme()
        assertFalse(proj.backgroundActive)
        assertEquals(2, proj.activeSubagentCount)
    }

    // ---- ISS-075: Top-bar model badge raw slug cleanup ----

    @Test
    fun iss075_humanizesLowercaseModelSlugsWhilePreservingReadableLabels() {
        assertEquals("Gemini 4 Neon", SessionCapabilities.humanizeModelSlug("gemini-4-neon"))
        assertEquals("Gemini 4 Neon", SessionCapabilities.humanizeModelSlug("models/gemini-4-neon"))
        assertEquals("GPT-6.2 Astra", SessionCapabilities.humanizeModelSlug("gpt-6.2-astra"))
        assertEquals("GPT-5.4", SessionCapabilities.humanizeModelSlug("gpt-5.4"))
        assertEquals("Claude Opus 4.6", SessionCapabilities.humanizeModelSlug("claude-opus-4-6"))
        assertEquals("Claude 3.5 Sonnet", SessionCapabilities.humanizeModelSlug("claude-3-5-sonnet"))
        assertEquals("Gemini 2.5 Pro", SessionCapabilities.humanizeModelSlug("gemini-2.5-pro"))
        assertEquals("DeepSeek R1", SessionCapabilities.humanizeModelSlug("deepseek-r1"))

        // Existing mixed-case or Chinese labels remain completely untouched
        assertEquals("GPT-6.2-Sol", SessionCapabilities.humanizeModelSlug("GPT-6.2-Sol"))
        assertEquals("Gemini 4 Neon", SessionCapabilities.humanizeModelSlug("Gemini 4 Neon"))
        assertEquals("Claude Opus 4.6 (Thinking)", SessionCapabilities.humanizeModelSlug("Claude Opus 4.6 (Thinking)"))
        assertEquals("露米默认模型", SessionCapabilities.humanizeModelSlug("露米默认模型"))

        // AI Studio read-only modelSettings with empty options and raw slug currentModelId
        val aiStudioSettings = SessionCapabilities.parseModelSettings(
            JSONObject()
                .put("sessionId", "aistudio:tab-1")
                .put("writable", false)
                .put("availability", "read_only")
                .put("current", JSONObject().put("modelId", "gemini-4-neon").put("thinking", "high"))
                .put("options", org.json.JSONArray())
        )!!
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatModelSettingsBadge(aiStudioSettings))

        // Compact badge with thinking tier
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatCompactModelBadge("gemini-4-neon · 高"))
        assertEquals("GPT-6.2 Astra · 极高", SessionCapabilities.formatCompactModelBadge("gpt-6.2-astra · xhigh"))
        assertEquals("Claude Opus 4.6 · 中", SessionCapabilities.formatCompactModelBadge("claude-opus-4-6 (Medium)"))
    }
}
