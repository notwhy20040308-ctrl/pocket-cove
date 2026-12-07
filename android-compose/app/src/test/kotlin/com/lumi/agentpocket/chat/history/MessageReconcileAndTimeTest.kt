package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.TimeZone
import kotlin.math.abs

class MessageReconcileAndTimeTest {
    private fun localMsg(id: String, opId: String, text: String, atts: List<String>, status: String = "queued") =
        MessageReconcile.MessageSig(
            id = id,
            operationId = opId,
            role = "user",
            text = text,
            attachmentIds = atts,
            isLocalOptimistic = MessageReconcile.isLocalOptimistic(id, opId, status, status)
        )

    private fun formalMsg(id: String, role: String, text: String, atts: List<String>, opId: String = "") =
        MessageReconcile.MessageSig(
            id = id,
            operationId = opId,
            role = role,
            text = text,
            attachmentIds = atts,
            isLocalOptimistic = false
        )

    @Test
    fun formalAttachmentReplacesUniqueLocalOptimisticBubble() {
        val list = listOf(
            formalMsg("m-old", "assistant", "之前的回复", emptyList()),
            localMsg("local-op-1", "op-1", "", listOf("att-20261122-aaa"))
        )
        val incoming = formalMsg("srv-msg-1", "user", "", listOf("att-20261122-aaa"))
        assertEquals(1, MessageReconcile.findReplacementIndex(list, incoming))
    }

    @Test
    fun independentAttachmentSendsAreNeverCollapsed() {
        val list = listOf(
            localMsg("local-op-1", "op-1", "", listOf("att-20261122-aaa")),
            localMsg("local-op-2", "op-2", "", listOf("att-20261122-bbb"))
        )
        val firstFormal = formalMsg("srv-msg-1", "user", "", listOf("att-20261122-aaa"))
        val secondFormal = formalMsg("srv-msg-2", "user", "", listOf("att-20261122-bbb"))
        assertEquals(0, MessageReconcile.findReplacementIndex(list, firstFormal))
        assertEquals(1, MessageReconcile.findReplacementIndex(list, secondFormal))
    }

    @Test
    fun ambiguousLocalCandidatesStayIndependent() {
        val list = listOf(
            localMsg("local-op-1", "op-1", "", listOf("att-same")),
            localMsg("local-op-2", "op-2", "", listOf("att-same"))
        )
        val incoming = formalMsg("srv-msg-1", "user", "", listOf("att-same"))
        assertEquals(-1, MessageReconcile.findReplacementIndex(list, incoming))
    }

    @Test
    fun committedPendingOpNotResurrectedOnReload() {
        val formal = listOf(
            formalMsg("srv-msg-1", "user", "", listOf("att-20261122-aaa")),
            formalMsg("srv-msg-2", "assistant", "收到截图", emptyList())
        )
        val committed = localMsg("local-op-1", "op-1", "", listOf("att-20261122-aaa"), status = "sending")
        val uncommitted = localMsg("local-op-2", "op-2", "", listOf("att-20261122-zzz"), status = "sending")
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(formal, committed))
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(formal, uncommitted))
    }

    @Test
    fun plainTextPendingOpRetiresOnceFormalUserTurnExistsAndNeverFlashesUserOnlyStub() {
        val formal = listOf(
            formalMsg("srv-u-1", "user", "帮我优化液体玻璃", emptyList()).copy(timestampMs = 12_000L),
            formalMsg("srv-a-1", "assistant", "已上线新版", emptyList())
        )
        val committedTextOp = localMsg("local-op-10", "op-10", "帮我优化液体玻璃", emptyList(), status = "queued").copy(timestampMs = 10_000L)
        val newUncommittedTextOp = localMsg("local-op-11", "op-11", "还有载入逻辑", emptyList(), status = "sending")
        assertTrue(MessageReconcile.isPendingAlreadyCommitted(formal, committedTextOp))
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(formal, newUncommittedTextOp))

        // Cache freshness: skip stale cache when desktop session moved ahead while online, allow when fresh or offline
        assertFalse(MessageReconcile.isCacheFreshForOpen(cachedCount = 0, cachedSavedAtMs = 10_000L, cachedLatestMsgMs = 10_000L, sessionUpdatedMs = 10_000L, isOnline = true))
        assertFalse(MessageReconcile.isCacheFreshForOpen(cachedCount = 12, cachedSavedAtMs = 10_000L, cachedLatestMsgMs = 10_000L, sessionUpdatedMs = 25_000L, isOnline = true))
        assertTrue(MessageReconcile.isCacheFreshForOpen(cachedCount = 12, cachedSavedAtMs = 25_000L, cachedLatestMsgMs = 24_000L, sessionUpdatedMs = 25_000L, isOnline = true))
        assertTrue(MessageReconcile.isCacheFreshForOpen(cachedCount = 12, cachedSavedAtMs = 10_000L, cachedLatestMsgMs = 10_000L, sessionUpdatedMs = 25_000L, isOnline = false))

        // Pending overlay on open: never flash user-only stubs when online with no displayed cache, and never resurrect queued/applied history
        assertFalse(MessageReconcile.shouldOverlayPendingOnOpen("queued", "queued", hasDisplayedCache = true, alreadyInCache = false, isOnline = true))
        assertFalse(MessageReconcile.shouldOverlayPendingOnOpen("sending", "sending", hasDisplayedCache = false, alreadyInCache = false, isOnline = true))
        assertTrue(MessageReconcile.shouldOverlayPendingOnOpen("sending", "sending", hasDisplayedCache = true, alreadyInCache = false, isOnline = true))
        assertTrue(MessageReconcile.shouldOverlayPendingOnOpen("uncertain", "uncertain", hasDisplayedCache = false, alreadyInCache = false, isOnline = false))
    }

    @Test
    fun repeatedShortTextRequiresANewUniqueUserTurnNearSubmission() {
        val pending = localMsg("local-1", "op1", "继续", emptyList()).copy(timestampMs = 700_000L)
        val recent = formalMsg("new", "user", "继续", emptyList()).copy(timestampMs = 701_000L)
        val old = recent.copy(id = "old", timestampMs = 100_000L)
        val later = recent.copy(id = "next", text = "好")
        val anchored = pending.copy(precedingMessageId = "old")
        fun committed(vararg messages: MessageReconcile.MessageSig) =
            MessageReconcile.isPendingAlreadyCommitted(messages.toList(), anchored)

        assertFalse(committed(old))
        assertTrue(committed(old, recent))
        assertFalse(committed(recent, old))
        assertFalse(committed(old, recent, later))
        assertFalse(committed(old, recent, recent.copy(id = "also-new")))
        assertFalse(committed(old, recent.copy(timestampMs = 731_000L)))
        assertFalse(committed(old, recent.copy(timestampMs = 0)))
        assertFalse(committed(old, recent.copy(operationId = "different")))
        val anotherSend = anchored.copy(id = "local-2", operationId = "op2")
        assertFalse(MessageReconcile.isPendingAlreadyCommitted(listOf(old, recent), anchored, listOf(anchored, anotherSend)))
        assertEquals(1, MessageReconcile.findReplacementIndex(listOf(old, anchored), recent))
        assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(anchored), recent))
        assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(pending), old))
        assertEquals(0, MessageReconcile.findReplacementIndex(listOf(pending), recent))
        assertEquals(-1, MessageReconcile.findReplacementIndex(listOf(pending, later), recent))
    }

    @Test
    fun utcAndLocalIsoTimestampsRenderConsistentlyInPhoneTimezone() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        assertEquals("11-22 12:19", PocketModels.shortTime("2026-11-22T04:19:00Z", shanghai))
        assertEquals("11-22 12:19", PocketModels.shortTime("2026-11-22T04:19:15.420Z", shanghai))
        assertEquals("11-22 12:19", PocketModels.shortTime("2026-11-22T12:19:00+08:00", shanghai))

        val nowUtc = PocketModels.nowIsoUtc()
        assertTrue("nowIsoUtc must end with Z: $nowUtc", nowUtc.endsWith("Z"))
        val deltaMs = abs(System.currentTimeMillis() - PocketModels.parseIsoMs(nowUtc))
        assertTrue("nowIsoUtc must match real UTC epoch (delta=${deltaMs}ms)", deltaMs < 5_000L)
    }

    @Test
    fun stopButtonFollowsCapabilitiesAndBackendStatus() {
        val lumiCaps = listOf("read", "observe", "send", "emergencyStop")
        val codexCaps = listOf("read", "observe", "send")
        val interruptCaps = listOf("read", "observe", "send", "interruptTurn")

        assertEquals(SessionCapabilities.StopAction.EMERGENCY_STOP, SessionCapabilities.resolveStopAction(lumiCaps, "running"))
        assertEquals(SessionCapabilities.StopAction.EMERGENCY_STOP, SessionCapabilities.resolveStopAction(lumiCaps, "waiting"))
        assertEquals(SessionCapabilities.StopAction.NONE, SessionCapabilities.resolveStopAction(lumiCaps, "idle"))

        assertEquals(SessionCapabilities.StopAction.NONE, SessionCapabilities.resolveStopAction(codexCaps, "running"))
        assertEquals(SessionCapabilities.StopAction.NONE, SessionCapabilities.resolveStopAction(codexCaps, "waiting"))

        assertEquals(SessionCapabilities.StopAction.INTERRUPT_TURN, SessionCapabilities.resolveStopAction(interruptCaps, "streaming"))
        assertEquals(SessionCapabilities.StopAction.NONE, SessionCapabilities.resolveStopAction(interruptCaps, "idle"))
    }

    @Test
    fun streamRateDistinguishesEmptySampleFromMeasuredSpeed() {
        assertEquals("暂无流式样本", SessionCapabilities.formatStreamRate(null))
        assertEquals("暂无流式样本", SessionCapabilities.formatStreamRate(0.0))
        assertEquals("暂无流式样本", SessionCapabilities.formatStreamRate(Double.NaN))
        assertEquals("均速 42.5 字/s", SessionCapabilities.formatStreamRate(42.5))
    }

    @Test
    fun apmMilestoneStatusMapsInProgressAndDeliveredClearly() {
        assertEquals(
            SessionCapabilities.ApmStatusMeta("进行中", SessionCapabilities.ApmTone.ACTIVE),
            SessionCapabilities.resolveApmStatus("in_progress", "in_progress")
        )
        assertEquals(
            SessionCapabilities.ApmStatusMeta("已交付", SessionCapabilities.ApmTone.DELIVERED),
            SessionCapabilities.resolveApmStatus("done", "verified")
        )
        assertEquals(
            SessionCapabilities.ApmStatusMeta("等待中", SessionCapabilities.ApmTone.WAITING),
            SessionCapabilities.resolveApmStatus("waiting", null)
        )
        assertEquals(
            SessionCapabilities.ApmStatusMeta("受阻", SessionCapabilities.ApmTone.BLOCKED),
            SessionCapabilities.resolveApmStatus("blocked", null)
        )
    }

    @Test
    fun v10CapabilitiesAndLocalOutlineAnchorsWorkCleanly() {
        val legacyCaps = listOf("read", "observe", "send")
        val v10Caps = listOf("read", "observe", "send", "sessionOutline", "editAndResend")

        assertFalse(SessionCapabilities.supportsSessionOutline(legacyCaps))
        assertFalse(SessionCapabilities.supportsEditAndResend(legacyCaps))
        assertTrue(SessionCapabilities.supportsSessionOutline(v10Caps))
        assertTrue(SessionCapabilities.supportsEditAndResend(v10Caps))

        val t1 = PocketModels.TurnNode().apply {
            id = "u-1"; turnIndex = 0; role = "user"; fullText = "把小冰箱改成上拉抽屉"; createdAt = "2026-11-22T12:10:00Z"
        }
        val t2 = PocketModels.TurnNode().apply {
            id = "a-1"; turnIndex = 1; role = "assistant"; fullText = "好的，普通回复不进目录"; createdAt = "2026-11-22T12:11:00Z"
        }
        val t3 = PocketModels.TurnNode().apply {
            id = "a-2"; turnIndex = 2; role = "assistant"; fullText = "已附实拍图"; hasAttachment = true; createdAt = "2026-11-22T12:12:00Z"
        }
        val t4 = PocketModels.TurnNode().apply {
            id = "u-2"; turnIndex = 3; role = "user"; fullText = "再来一版暗夜黑配色"; createdAt = "2026-11-22T12:15:00Z"
        }
        val t5 = PocketModels.TurnNode().apply {
            id = "a-3"; turnIndex = 4; role = "assistant"; shortLabel = "构建报错"; fullText = ""; status = "error"; createdAt = "2026-11-22T12:16:00Z"
        }

        val all = SessionCapabilities.buildLocalOutline(listOf(t1, t2, t3, t4, t5))
        // Outline v2: pure 1-row-per-user-turn index; child attachments and real failures roll up onto their owning turn
        assertEquals(2, all.size)
        assertEquals("u-1", all[0].messageId)
        assertEquals(1, all[0].userTurnNumber)
        assertTrue(all[0].hasAttachment)
        assertFalse(all[0].isError)
        assertEquals("u-2", all[1].messageId)
        assertEquals(2, all[1].userTurnNumber)
        assertTrue(all[1].isError)

        val filtered = SessionCapabilities.buildLocalOutline(listOf(t1, t2, t3, t4, t5), "暗夜黑")
        assertEquals(1, filtered.size)
        assertEquals("u-2", filtered[0].messageId)
    }

    @Test
    fun modelSettingsCapabilityThinkingResolutionAndScopeCopyWorkCleanly() {
        assertFalse(SessionCapabilities.supportsModelSettings(listOf("read", "send")))
        assertTrue(SessionCapabilities.supportsModelSettings(listOf("read", "send", "modelSettings")))

        val optA = SessionCapabilities.ModelOption(
            id = "gpt-6.2-sol",
            label = "GPT-6.2-Sol",
            thinking = listOf(
                SessionCapabilities.ThinkingOption("low", "低"),
                SessionCapabilities.ThinkingOption("high", "高")
            ),
            defaultThinking = "high"
        )
        val optB = SessionCapabilities.ModelOption(
            id = "gemini-3.8-flash",
            label = "gemini-3.8-flash",
            thinking = listOf(SessionCapabilities.ThinkingOption("low", "低")),
            defaultThinking = null
        )

        assertEquals("low", SessionCapabilities.resolveThinkingForModel(optA, "low"))
        assertEquals("high", SessionCapabilities.resolveThinkingForModel(optA, "medium"))
        assertEquals("low", SessionCapabilities.resolveThinkingForModel(optB, "high"))

        assertEquals("露米网页与 QQ 的后续回复一起生效", SessionCapabilities.scopeDescription("runtime"))
        assertEquals("此会话的后续回复", SessionCapabilities.scopeDescription("session"))

        val state = SessionCapabilities.ModelSettingsState(
            sessionId = "lumi:main",
            revision = "1",
            scope = "runtime",
            effective = "next_turn",
            provider = "OpenAI Codex (legacy)",
            currentModelId = "gpt-6.2-sol",
            currentThinking = "high",
            options = listOf(optA),
            writable = true
        )
        assertEquals("GPT-6.2-Sol · 高", SessionCapabilities.formatModelSettingsBadge(state))

        // Null thinking field (e.g. Codex session initial state) renders clean model badge without literal "null"
        val codexNullThinking = SessionCapabilities.ModelSettingsState(
            sessionId = "codex:test-1",
            revision = "rev-1",
            scope = "session",
            effective = "next_turn",
            provider = "local",
            currentModelId = "gpt-6.1-sol",
            currentThinking = "",
            options = listOf(
                SessionCapabilities.ModelOption(
                    id = "gpt-6.1-sol",
                    label = "GPT-6.1-Sol",
                    thinking = listOf(
                        SessionCapabilities.ThinkingOption("low", "低"),
                        SessionCapabilities.ThinkingOption("high", "高")
                    ),
                    defaultThinking = "low"
                )
            ),
            writable = true
        )
        assertEquals("GPT-6.1-Sol", SessionCapabilities.formatModelSettingsBadge(codexNullThinking))
    }

    @Test
    fun uiConfigSignedVerificationAntiRollbackAndClampingWork() {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val rootKp = kpg.generateKeyPair()
        val pubKp = kpg.generateKeyPair()
        val enc = Base64.getUrlEncoder().withoutPadding()
        val rootPubB64 = enc.encodeToString(rootKp.public.encoded)
        val pubPubB64 = enc.encodeToString(pubKp.public.encoded)

        fun signEnvelope(key: PrivateKey, payloadJson: JSONObject): JSONObject {
            val bytes = payloadJson.toString().toByteArray(Charsets.UTF_8)
            val sig = Signature.getInstance("SHA256withECDSA").run {
                initSign(key)
                update(bytes)
                sign()
            }
            return JSONObject()
                .put("payload", enc.encodeToString(bytes))
                .put("signature", enc.encodeToString(sig))
        }

        val grant = signEnvelope(
            rootKp.private,
            JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", "stable")
                .put("publicKey", pubPubB64)
                .put("expiresAt", "2099-01-01T00:00:00Z")
        )
        val cfgPayload = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "stable")
            .put("revision", 5L)
            .put("publishedAt", "2026-11-24T10:00:00Z")
            .put("strings", JSONObject().put("sendModeQueue", "等待").put("sendModeSteer", "即时"))
            .put("glass", JSONObject().put("nightCardAlpha", 9.9).put("nightGlowScale", 0.01))
            .put("flags", JSONObject().put("collapseSubagentSessions", true).put("collapseAccountPanelByDefault", false))

        val envelope = JSONObject()
            .put("grant", grant)
            .put("config", signEnvelope(pubKp.private, cfgPayload))

        val parsed = UiConfigStore.verifyAndParse(rootPubB64, envelope, minRevision = 1L)
        assertNotNull(parsed)
        assertEquals(5L, parsed!!.revision)
        assertEquals("等待", parsed.sendModeQueue)
        assertEquals("即时", parsed.sendModeSteer)
        // Out-of-range optical floats are safely clamped
        assertEquals(0.85f, parsed.nightCardAlpha, 0.001f)
        assertEquals(0.25f, parsed.nightGlowScale, 0.001f)
        assertTrue(parsed.collapseSubagentSessions)
        assertFalse(parsed.collapseAccountPanelByDefault)

        // Anti-rollback: revision < minRevision is rejected
        assertNull(UiConfigStore.verifyAndParse(rootPubB64, envelope, minRevision = 6L))

        // Tampered payload is rejected
        val tampered = JSONObject(envelope.toString())
        val tamperedCfg = tampered.getJSONObject("config")
        tamperedCfg.put("payload", enc.encodeToString(cfgPayload.put("revision", 99L).toString().toByteArray()))
        assertNull(UiConfigStore.verifyAndParse(rootPubB64, tampered, minRevision = 1L))
    }

    @Test
    fun sessionPreviewCleaningRelativeTimeAndSubagentDetectionWork() {
        assertEquals("v1.0.34 已上线", SessionDisplayFormatters.cleanSessionPreview("### **v1.0.34** `已上线`\n第二行内容"))
        assertEquals("已核实：当前端口正常", SessionDisplayFormatters.cleanSessionPreview("> - 已核实：当前端口正常"))
        assertEquals("", SessionDisplayFormatters.cleanSessionPreview("   \n  "))

        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        val nowMs = PocketModels.parseIsoMs("2026-11-24T17:50:00+08:00")
        assertEquals("17:10", SessionDisplayFormatters.compactRelativeTime(PocketModels.parseIsoMs("2026-11-24T17:10:00+08:00"), nowMs, shanghai))
        assertEquals("昨天", SessionDisplayFormatters.compactRelativeTime(PocketModels.parseIsoMs("2026-11-23T22:05:00+08:00"), nowMs, shanghai))
        assertEquals("11-22", SessionDisplayFormatters.compactRelativeTime(PocketModels.parseIsoMs("2026-11-22T09:30:00+08:00"), nowMs, shanghai))

        assertTrue(SessionDisplayFormatters.isSubagentOrAutoSession("Antigravity · e003d7f", "hello", "idle"))
        assertTrue(SessionDisplayFormatters.isSubagentOrAutoSession("普通标题", "Done and sent to parent agent.", "idle"))
        // Actively running or streaming subagent stays visible in primary list
        assertFalse(SessionDisplayFormatters.isSubagentOrAutoSession("Antigravity · e003d7f", "working...", "running"))
        assertFalse(SessionDisplayFormatters.isSubagentOrAutoSession("Codex · abc1234", "streaming...", "streaming"))
        assertFalse(SessionDisplayFormatters.isSubagentOrAutoSession("AgentPocket 架构与交互优化", "已发布新版", "idle"))
    }

    @Test
    fun p3jSendModesContractHandlesSupportedAvailableReasonsAndLegacyFallback() {
        // 1. Supported immediate mode while TURN_IDLE & writable queue available: starts new turn via queue instead of locking Send button (P-2UH)
        val idleModes = WorkbenchModels.parseSendModes(
            JSONObject()
                .put("wait", JSONObject().put("wireMode", "queue").put("supported", true).put("available", true))
                .put("immediate", JSONObject().put("wireMode", "steer").put("supported", true).put("available", false).put("reasonCode", "TURN_IDLE"))
        )
        val idleCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "idle",
            currentTurnId = "",
            sendModes = idleModes
        )
        assertTrue(idleCtrl.canQueue)
        assertTrue(idleCtrl.canSelectSteer)
        assertTrue(idleCtrl.canSteer)
        assertTrue(idleCtrl.immediateStartsNewTurn)
        assertEquals("立即开始回复", idleCtrl.steerReason)
        assertEquals("queue", resolveEffectiveSendWirePayload("steer", idleCtrl, idleModes).wireMode)

        // 2. TURN_SYNCING while active: pre-selectable, displays syncing hint
        val syncModes = WorkbenchModels.parseSendModes(
            JSONObject()
                .put("wait", JSONObject().put("wireMode", "queue").put("supported", true).put("available", true))
                .put("immediate", JSONObject().put("wireMode", "steer").put("supported", true).put("available", false).put("reasonCode", "TURN_SYNCING"))
        )
        val syncCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "unknown",
            currentTurnId = "",
            sendModes = syncModes
        )
        assertTrue(syncCtrl.canSelectSteer)
        assertFalse(syncCtrl.canSteer)
        assertEquals("正在同步当前轮", syncCtrl.steerReason)

        // 3. Available immediate mode with expectedTurnId: ready to send steer with exact expectedTurnId
        val readyModes = WorkbenchModels.parseSendModes(
            JSONObject()
                .put("wait", JSONObject().put("wireMode", "queue").put("supported", true).put("available", true))
                .put("immediate", JSONObject().put("wireMode", "steer").put("supported", true).put("available", true).put("expectedTurnId", "agy-turn-99"))
        )
        val readyCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "",
            sendModes = readyModes
        )
        assertTrue(readyCtrl.canSelectSteer)
        assertTrue(readyCtrl.canSteer)
        assertEquals("agy-turn-99", readyCtrl.expectedTurnId)
        assertTrue(readyCtrl.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = false))
        assertTrue(readyCtrl.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))

        // 4. Legacy fallback when sendModes is absent
        val legacyCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "legacy-turn-7",
            sendModes = null
        )
        assertTrue(legacyCtrl.canSteer)
        assertEquals("legacy-turn-7", legacyCtrl.expectedTurnId)

        // 5. ISS-357: After silent control slash command (/compact) with no live run progress,
        // stale TURN_SYNCING must not trap Instant mode or show "正在同步当前轮".
        assertTrue(WorkbenchModels.isSilentControlSlashCommand("/compact"))
        assertTrue(WorkbenchModels.isSilentControlSlashCommand("  /compact focus on perf "))
        assertFalse(WorkbenchModels.isSilentControlSlashCommand("普通消息"))
        val postCompactCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "unknown",
            currentTurnId = "",
            sendModes = syncModes,
            hasLiveRunProgress = false,
            lastMessageIsSilentControl = true,
        )
        assertTrue(postCompactCtrl.canSteer)
        assertTrue(postCompactCtrl.immediateStartsNewTurn)
        assertFalse(postCompactCtrl.steerReason.contains("正在同步当前轮"))

        // 6. P-2M0: Running session that already received a live turnId via progress must unlock steer
        // even when cached sendModes still holds stale TURN_SYNCING.
        val syncedLiveCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "agy-live-turn-42",
            sendModes = syncModes,
            hasLiveRunProgress = true,
        )
        assertTrue(syncedLiveCtrl.canSteer)
        assertEquals("agy-live-turn-42", syncedLiveCtrl.expectedTurnId)
        assertFalse(syncedLiveCtrl.steerReason.contains("正在同步当前轮"))
        assertFalse(WorkbenchModels.shouldShowComposerSteerHint(WorkbenchModels.SendActionKind.STEER, syncedLiveCtrl, online = true))

        // 7. P-2OJ / P-2UH: Confirmed idle session with stale TURN_SYNCING clears stale turnId,
        // never shows "正在同步当前轮", and starts a new turn via safe queue wire fallback (never forging steer).
        val idleStaleCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "idle",
            currentTurnId = "",
            sendModes = syncModes,
            hasLiveRunProgress = false,
        )
        assertTrue(idleStaleCtrl.canQueue)
        assertTrue(idleStaleCtrl.canSteer)
        assertTrue(idleStaleCtrl.immediateStartsNewTurn)
        assertEquals("", idleStaleCtrl.expectedTurnId)
        assertFalse(idleStaleCtrl.steerReason.contains("正在同步当前轮"))
        assertEquals("立即开始回复", idleStaleCtrl.steerReason)
        assertEquals("queue", resolveEffectiveSendWirePayload("steer", idleStaleCtrl, syncModes).wireMode)

        val reconciledIdle = reconcileSendModesWithLiveTurn(
            sendModes = syncModes,
            active = false,
            liveTurnId = "",
            confirmedInactive = true,
            authoritativePayload = false,
        )
        assertFalse(reconciledIdle?.immediate?.available == true)
        assertNull(reconciledIdle?.immediate?.target)
        assertNull(reconciledIdle?.immediate?.expectedTurnId)
        assertEquals("TURN_IDLE", reconciledIdle?.immediate?.reasonCode)
    }

    @Test
    fun idleTurnSyncingAndAuthoritativeSendModesRegressionSuite() {
        val sid = "antigravity:fix-c-sendmodes"
        fun sendModesJson(
            waitAvailable: Boolean = true,
            immAvailable: Boolean = false,
            target: String? = null,
            expectedTurnId: String? = null,
            reasonCode: String? = null,
        ): JSONObject = JSONObject()
            .put("wait", JSONObject().put("wireMode", "queue").put("supported", true).put("available", waitAvailable))
            .put(
                "immediate",
                JSONObject()
                    .put("wireMode", "steer")
                    .put("supported", true)
                    .put("available", immAvailable)
                    .apply {
                        if (target != null) put("target", target)
                        if (expectedTurnId != null) put("expectedTurnId", expectedTurnId)
                        if (reasonCode != null) put("reasonCode", reasonCode)
                    }
            )

        val staleSyncWithTurn = WorkbenchModels.parseSendModes(
            sendModesJson(immAvailable = false, expectedTurnId = "turn-stale-9", reasonCode = "TURN_SYNCING")
        )!!
        val freshTurnSyncing = WorkbenchModels.parseSendModes(
            sendModesJson(immAvailable = false, reasonCode = "TURN_SYNCING")
        )!!
        val freshTurnIdle = WorkbenchModels.parseSendModes(
            sendModesJson(immAvailable = false, reasonCode = "TURN_IDLE")
        )!!
        val freshNewTurn = WorkbenchModels.parseSendModes(
            sendModesJson(immAvailable = true, target = "new_turn")
        )!!

        val baseSession = PocketModels.SessionItem().apply {
            id = sid
            agent = "antigravity"
            status = "running"
            displayTitle = "Fix-C Regression"
            writable = true
            capabilities.addAll(listOf("read", "send", "steer"))
        }

        // 1. Snapshot load with idle + omitted sendModes clears stale TURN_SYNCING & expectedTurnId
        val runningState = AgentPocketUiState(
            activeSession = baseSession,
            sessions = listOf(baseSession),
            chatStatus = "running",
            currentTurnId = "turn-stale-9",
            liveSteerAvailable = true,
            liveSendModes = staleSyncWithTurn,
        )
        val idleSnapRes = JSONObject().put("status", "idle").put("currentTurnId", JSONObject.NULL)
        val afterIdleSnap = applySessionSnapshotMetadata(
            st = runningState,
            sid = sid,
            res = idleSnapRes,
            snapshotObj = null,
            progressObj = null,
            refreshed = null,
        )
        assertEquals("idle", afterIdleSnap.chatStatus)
        assertEquals("", afterIdleSnap.currentTurnId)
        assertFalse(afterIdleSnap.liveSteerAvailable)
        assertFalse(afterIdleSnap.liveSendModes?.immediate?.available == true)
        assertNull(afterIdleSnap.liveSendModes?.immediate?.expectedTurnId)
        assertNull(afterIdleSnap.liveSendModes?.immediate?.target)
        assertEquals("TURN_IDLE", afterIdleSnap.liveSendModes?.immediate?.reasonCode)

        // 2. Cold-open with idle + stale expectedTurnId & TURN_SYNCING does not seed initTurnId or leave TURN_SYNCING
        val coldOpenSession = PocketModels.SessionItem().apply {
            id = sid
            agent = "antigravity"
            status = "idle"
            displayTitle = "Cold Open Idle"
            writable = true
            currentTurnId = null
            capabilities.addAll(listOf("read", "send", "steer"))
            raw = JSONObject()
                .put("id", sid)
                .put("status", "idle")
                .put("sendModes", sendModesJson(immAvailable = false, expectedTurnId = "turn-old-1", reasonCode = "TURN_SYNCING"))
        }
        val coldOpen = resolveInitialSessionSendState(coldOpenSession)
        assertEquals("", coldOpen.turnId)
        assertFalse(coldOpen.sendModes?.immediate?.available == true)
        assertNull(coldOpen.sendModes?.immediate?.expectedTurnId)
        assertNull(coldOpen.sendModes?.immediate?.target)
        assertEquals("TURN_IDLE", coldOpen.sendModes?.immediate?.reasonCode)

        // 3. SSE status = "queued" does NOT trigger confirmedInactive and preserves gateway's TURN_SYNCING
        val queuedPayload = JSONObject()
            .put("status", "queued")
            .put("sendModes", sendModesJson(immAvailable = false, reasonCode = "TURN_SYNCING"))
        val queuedOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = runningState.copy(liveSendModes = freshTurnSyncing, currentTurnId = ""),
            sid = sid,
            payload = queuedPayload,
        )
        assertFalse(queuedOutcome.becameInactive)
        assertFalse(queuedOutcome.transitionedFromActive)
        assertEquals("queued", queuedOutcome.state.chatStatus)
        assertEquals("TURN_SYNCING", queuedOutcome.state.liveSendModes?.immediate?.reasonCode)
        assertFalse(queuedOutcome.state.liveSendModes?.immediate?.available == true)
        val queuedControls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = queuedOutcome.state.chatStatus,
            currentTurnId = queuedOutcome.state.currentTurnId,
            sendModes = queuedOutcome.state.liveSendModes,
        )
        assertEquals("正在同步当前轮", queuedControls.steerReason)
        assertFalse(queuedControls.canSteer)

        // 4. SSE status = "unknown" does NOT trigger confirmedInactive and preserves currentTurnId & TURN_SYNCING
        val unknownOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = runningState.copy(liveSendModes = freshTurnSyncing, currentTurnId = "turn-active-7"),
            sid = sid,
            payload = JSONObject().put("status", "unknown"),
        )
        assertFalse(unknownOutcome.becameInactive)
        assertFalse(unknownOutcome.transitionedFromActive)
        assertEquals("turn-active-7", unknownOutcome.state.currentTurnId)
        assertEquals("TURN_SYNCING", unknownOutcome.state.liveSendModes?.immediate?.reasonCode)

        // 4b. SSE status = "idle" with contradictory stale expectedTurnId clears both currentTurnId and expectedTurnId
        val idleContradictoryOutcome = SessionStreamEventProcessor.applyStatusEventState(
            current = runningState,
            sid = sid,
            payload = JSONObject()
                .put("status", "idle")
                .put("currentTurnId", JSONObject.NULL)
                .put("sendModes", sendModesJson(immAvailable = true, expectedTurnId = "turn-stale-9")),
        )
        assertTrue(idleContradictoryOutcome.becameInactive)
        assertEquals("", idleContradictoryOutcome.state.currentTurnId)
        assertNull(idleContradictoryOutcome.state.liveSendModes?.immediate?.expectedTurnId)
        assertFalse(idleContradictoryOutcome.state.liveSendModes?.immediate?.available == true)

        // 5. Terminal error / stopped hides "正在同步当前轮" and allows starting a new turn via safe queue fallback (P-2UH)
        for (terminalStatus in listOf("error", "failed", "stopped", "cancelled")) {
            val terminalWithSyncing = WorkbenchModels.resolveSendControls(
                capabilities = listOf("read", "send", "steer"),
                writable = true,
                online = true,
                chatStatus = terminalStatus,
                currentTurnId = "turn-stale-9",
                sendModes = freshTurnSyncing,
                hasLiveRunProgress = false,
            )
            assertTrue("Status $terminalStatus allows starting a new turn when queue is writable", terminalWithSyncing.canSteer)
            assertTrue("Status $terminalStatus starts a new turn via safe queue fallback", terminalWithSyncing.immediateStartsNewTurn)
            assertEquals("", terminalWithSyncing.expectedTurnId)
            assertFalse("Status $terminalStatus must not show 正在同步当前轮", terminalWithSyncing.steerReason.contains("正在同步当前轮"))
            assertEquals("立即开始回复", terminalWithSyncing.steerReason)
            assertEquals("queue", resolveEffectiveSendWirePayload("steer", terminalWithSyncing, freshTurnSyncing).wireMode)

            val terminalWithTurnIdle = WorkbenchModels.resolveSendControls(
                capabilities = listOf("read", "send", "steer"),
                writable = true,
                online = true,
                chatStatus = terminalStatus,
                currentTurnId = "",
                sendModes = freshTurnIdle,
                hasLiveRunProgress = false,
            )
            assertTrue(terminalWithTurnIdle.canSteer)
            assertTrue(terminalWithTurnIdle.immediateStartsNewTurn)
            assertEquals("立即开始回复", terminalWithTurnIdle.steerReason)
            assertEquals("queue", resolveEffectiveSendWirePayload("steer", terminalWithTurnIdle, freshTurnIdle).wireMode)
        }

        // 6. Explicit fresh sendModes from gateway is respected as authoritative
        val freshSyncSnap = applySessionSnapshotMetadata(
            st = runningState,
            sid = sid,
            res = JSONObject()
                .put("status", "idle")
                .put("currentTurnId", JSONObject.NULL)
                .put("sendModes", sendModesJson(immAvailable = false, reasonCode = "TURN_SYNCING")),
            snapshotObj = null,
            progressObj = null,
            refreshed = null,
        )
        assertEquals("TURN_SYNCING", freshSyncSnap.liveSendModes?.immediate?.reasonCode)
        assertFalse(freshSyncSnap.liveSendModes?.immediate?.available == true)

        val freshNewTurnSnap = applySessionSnapshotMetadata(
            st = runningState,
            sid = sid,
            res = JSONObject()
                .put("status", "idle")
                .put("currentTurnId", JSONObject.NULL)
                .put("sendModes", sendModesJson(immAvailable = true, target = "new_turn")),
            snapshotObj = null,
            progressObj = null,
            refreshed = null,
        )
        assertTrue(freshNewTurnSnap.liveSendModes?.immediate?.available == true)
        assertEquals("new_turn", freshNewTurnSnap.liveSendModes?.immediate?.target)
        assertNull(freshNewTurnSnap.liveSendModes?.immediate?.expectedTurnId)
        assertNull(freshNewTurnSnap.liveSendModes?.immediate?.reasonCode)

        // 7. Submission wire routing: authoritative new_turn uses steer without expectedTurnId;
        // fallback new-turn (e.g. post-/compact) routes via queue without expectedTurnId;
        // active mid-turn steer attaches exact expectedTurnId.
        val authNewTurnCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "idle",
            currentTurnId = "turn-stale-9",
            sendModes = freshNewTurn,
        )
        val authWire = resolveEffectiveSendWirePayload("steer", authNewTurnCtrl, freshNewTurn)
        assertEquals("steer", authWire.wireMode)
        assertNull(authWire.expectedTurnId)

        val postCompactCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "unknown",
            currentTurnId = "",
            sendModes = freshTurnSyncing,
            hasLiveRunProgress = false,
            lastMessageIsSilentControl = true,
        )
        val postCompactWire = resolveEffectiveSendWirePayload("steer", postCompactCtrl, freshTurnSyncing)
        assertEquals("queue", postCompactWire.wireMode)
        assertNull(postCompactWire.expectedTurnId)

        val liveRunningModes = WorkbenchModels.parseSendModes(
            sendModesJson(immAvailable = true, expectedTurnId = "turn-live-77")
        )!!
        val liveRunningCtrl = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "turn-live-77",
            sendModes = liveRunningModes,
        )
        val liveSteerWire = resolveEffectiveSendWirePayload("steer", liveRunningCtrl, liveRunningModes)
        assertEquals("steer", liveSteerWire.wireMode)
        assertEquals("turn-live-77", liveSteerWire.expectedTurnId)
    }

    @Test
    fun p3jUsageHeatmapSeparatesMissingZeroIntensityAndPreservesPointsOnCollecting() {
        val sample = JSONObject(
            """
            {
              "ok": true,
              "schemaVersion": 1,
              "granularity": "day",
              "timeZone": "Asia/Shanghai",
              "from": "2026-10-28",
              "to": "2026-11-24",
              "retryAfterMs": 8000,
              "series": [
                {
                  "agent": "lumi",
                  "source": "lumi.usage_statistics",
                  "coverage": "source_days",
                  "inputBasis": "includes_cache_read",
                  "status": "available",
                  "points": [
                    { "date": "2026-10-28", "requests": 0, "measuredRequests": 0 },
                    { "date": "2026-11-21", "requests": 937, "measuredRequests": 893, "inputTokens": 82036903, "cachedInputTokens": 76784256, "outputTokens": 170653 }
                  ]
                },
                {
                  "agent": "codex",
                  "source": "codex.token_usage_record",
                  "coverage": "local_measurements",
                  "inputBasis": "includes_cache_read",
                  "status": "available",
                  "points": [
                    { "date": "2026-11-22", "measuredRequests": 2893, "inputTokens": 632798143, "outputTokens": 974811 }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        val parsed = UsageHeatmapModels.parse(sample)
        assertNotNull(parsed)
        assertEquals(8000L, parsed!!.retryAfterMs)
        assertEquals(2, parsed.series.size)

        val lumi = parsed.series.first { it.agent == "lumi" }
        val grid = UsageHeatmapModels.buildCalendarGrid(parsed, lumi)
        val nonBlank = grid.filterNotNull()
        assertEquals(28, nonBlank.size)
        // 2026-10-28 is Wednesday -> 2 leading weekday blanks (Mon, Tue)
        assertEquals(2, grid.indexOfFirst { it != null })

        val dayZero = nonBlank.first { it.date == "2026-10-28" }
        val dayMissing = nonBlank.first { it.date == "2026-10-29" }
        val dayPeak = nonBlank.first { it.date == "2026-11-21" }
        assertEquals(HeatmapCellState.ZERO, dayZero.state)
        assertEquals(0L, dayZero.point!!.measuredRequests)
        assertEquals(HeatmapCellState.MISSING, dayMissing.state)
        assertNull(dayMissing.point)
        assertEquals(HeatmapCellState.LEVEL_4, dayPeak.state)

        // Retain existing points when a refresh enters collecting/stale with empty points
        val collectingIncoming = UsageHeatmapModels.parse(
            JSONObject(
                """
                {
                  "schemaVersion": 1,
                  "granularity": "day",
                  "timeZone": "Asia/Shanghai",
                  "from": "2026-10-28",
                  "to": "2026-11-24",
                  "retryAfterMs": 5000,
                  "series": [
                    { "agent": "codex", "source": "codex.token_usage_record", "coverage": "local_measurements", "inputBasis": "includes_cache_read", "status": "collecting", "points": [] }
                  ]
                }
                """.trimIndent()
            )
        )
        val merged = UsageHeatmapModels.merge(parsed, collectingIncoming)!!
        val codexMerged = merged.series.first { it.agent == "codex" }
        assertEquals("collecting", codexMerged.status)
        assertEquals(1, codexMerged.points.size)
        assertEquals("2026-11-22", codexMerged.points[0].date)
    }

    @Test
    fun fridgeDiscardProjectionHandlesPartialUnitConversionAndFullZeroing() {
        val snap = JSONObject(
            """
            {
              "items": [
                { "id": "it-milk", "name": "牛奶", "quantity": "1", "unit": "L", "location": "冷藏", "version": 2 }
              ],
              "wishes": [],
              "events": []
            }
            """.trimIndent()
        )
        // Partial discard with unit conversion: 400 mL out of 1 L -> 0.6 L
        val partialOp = JSONObject(
            """
            {
              "kind": "discard",
              "item_id": "it-milk",
              "data": { "quantity": "400", "unit": "mL", "note": "变质发霉" }
            }
            """.trimIndent()
        )
        PocketStore.projectFridge(snap, partialOp)
        val afterPartial = snap.getJSONArray("items").getJSONObject(0)
        assertEquals("0.6", afterPartial.getString("quantity"))
        assertEquals(3, afterPartial.getInt("version"))

        // Remaining full discard -> 0
        val restOp = JSONObject(
            """
            {
              "kind": "discard",
              "item_id": "it-milk",
              "data": { "quantity": "0.6", "unit": "L", "note": "过期" }
            }
            """.trimIndent()
        )
        PocketStore.projectFridge(snap, restOp)
        val afterFull = snap.getJSONArray("items").getJSONObject(0)
        assertEquals("0", afterFull.getString("quantity"))
        assertEquals(4, afterFull.getInt("version"))

        // Dynamic enum resolution from shared /v1/capabilities with safe fallback
        val caps = JSONObject("""{"enums":{"discard_reasons":["过期","变质","自定义原因"]}}""")
        assertEquals(listOf("过期", "变质", "自定义原因"), fridgeEnumList(caps, "discard_reasons", listOf("默认")))
        assertEquals(listOf("默认"), fridgeEnumList(null, "discard_reasons", listOf("默认")))
    }
}
