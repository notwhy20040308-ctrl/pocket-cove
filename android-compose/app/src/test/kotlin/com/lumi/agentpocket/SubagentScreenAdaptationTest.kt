package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI

/**
 * ISS-209: Dedicated verification suite for subagent screen adaptation:
 * 1) Real role / readable Chinese top-bar title & subtitle (no bare `"self"`),
 * 2) Model badge redundancy stripping (`Tiered Xhigh · 高` -> `· 极高`) and read-only dropdown hiding,
 * 3) Persistent F2 SECONDARY equal-size three-starburst header badge on leaf subagents (`total == 0`),
 * 4) Live subagent execution card replacing cold empty-history text + strict Paper 0 GlassProbe isolation.
 */
class SubagentScreenAdaptationTest {

    private fun sampleSession(
        displayTitle: String = "self",
        sessionKind: String = "subagent",
        parentSessionId: String = "parent-01",
        status: String = "running",
        subagentRole: String = "",
        subagentNickname: String = "",
        summary: String = "",
        runHeadline: String = "",
        turnStartedAt: String = ""
    ): SessionProjection = SessionProjection(
        id = "sub-01",
        agent = "antigravity",
        displayTitle = displayTitle,
        preview = "",
        status = status,
        updatedAt = "",
        accountRef = "",
        runHeadline = runHeadline,
        turnStartedAt = turnStartedAt,
        sessionKind = sessionKind,
        modelId = "Gemini 4 Hydrogen Tiered Xhigh",
        timestampMs = 0L,
        writable = false,
        capabilities = setOf("read", "sessionTelemetry"),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "proj-1",
        projectName = "AgentPocket",
        parentSessionId = parentSessionId,
        subagentRole = subagentRole,
        subagentNickname = subagentNickname,
        summary = summary
    )

    @Test
    fun resolvesReadableTopBarTitleAndSubtitleForSubagentsWithoutExposingBareSelf() {
        // Real non-bare subagentRole wins over bare "self"
        assertEquals(
            "Android Compose UI 工程师",
            resolveChatTopBarTitle(sampleSession(displayTitle = "self", subagentRole = "Android Compose UI 工程师"))
        )
        // Non-bare title is preserved directly
        assertEquals(
            "排查构建缓存失效根因",
            resolveChatTopBarTitle(sampleSession(displayTitle = "排查构建缓存失效根因", subagentRole = "self"))
        )
        // Bare title with summary falls back to summary
        assertEquals(
            "核对 v1.0.182 差异提交",
            resolveChatTopBarTitle(sampleSession(displayTitle = "self", summary = "核对 v1.0.182 差异提交"))
        )
        // Bare title with nickname falls back to nickname
        assertEquals(
            "界面巡检员",
            resolveChatTopBarTitle(sampleSession(displayTitle = "子代理 · self", subagentNickname = "界面巡检员"))
        )
        // Bare internal type names map cleanly to readable Chinese fallbacks
        assertEquals("子代理会话", resolveChatTopBarTitle(sampleSession(displayTitle = "self")))
        assertEquals("研究子代理", resolveChatTopBarTitle(sampleSession(displayTitle = "research")))
        assertEquals("浏览子代理", resolveChatTopBarTitle(sampleSession(displayTitle = "browser")))
        assertEquals("图像子代理", resolveChatTopBarTitle(sampleSession(displayTitle = "image-generator")))
        assertEquals("子代理会话", resolveChatTopBarTitle(sampleSession(displayTitle = "subagent")))
        assertEquals("子代理会话", resolveChatTopBarTitle(sampleSession(displayTitle = "")))

        // Primary session keeps its exact displayTitle untouched
        val primary = sampleSession(displayTitle = "self", sessionKind = "primary", parentSessionId = "")
        assertEquals("self", resolveChatTopBarTitle(primary))

        // PocketModels.SessionItem.forTheme propagates subagentRole / subagentNickname / summary
        val rawItem = PocketModels.SessionItem().apply {
            id = "sub-raw"
            agent = "antigravity"
            displayTitle = "self"
            sessionKind = "subagent"
            parentSessionId = "parent-99"
            subagentRole = "Codebase Researcher"
            raw = JSONObject().put("summary", "梳理主题引擎契约")
        }
        val projected = rawItem.forTheme()
        assertEquals("Codebase Researcher", projected.subagentRole)
        assertEquals("梳理主题引擎契约", projected.summary)
        assertEquals("Codebase Researcher", resolveChatTopBarTitle(projected))

        // Subtitle clearly prefixes "子代理 · " for any secondary session (including parentSessionId-only)
        val runningStatus = SessionDisplayStatusResolver.resolve("running")
        val idleStatus = SessionDisplayStatusResolver.resolve("idle")
        val parentOnlySecondary = sampleSession(sessionKind = "primary", parentSessionId = "parent-77")
        assertEquals(
            "子代理 · 运行中",
            resolveChatTopBarSubtitle(parentOnlySecondary, runningStatus, "running", "", false, paper = false)
        )
        assertEquals(
            "子代理 · 空闲",
            resolveChatTopBarSubtitle(parentOnlySecondary, idleStatus, "idle", "", false, paper = false)
        )
        assertEquals(
            "子代理 · 落笔中",
            resolveChatTopBarSubtitle(parentOnlySecondary, runningStatus, "streaming", "", false, paper = true)
        )
    }

    @Test
    fun stripsRedundantTieredEffortsAndGatesDropdownCaretToWritableSelectors() {
        // Deduplication & Tiered <Effort> normalization
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Xhigh · 高")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Xhigh · 极高")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Xhigh")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered High")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 中",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Medium")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 低",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Low")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极低",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Tiered Minimal")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Xhigh")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("Gemini 4 Hydrogen Extra High")
        )
        assertEquals(
            "Gemini 4 Hydrogen · 极高",
            SessionCapabilities.formatCompactModelBadge("gemini-4-hydrogen-tiered-xhigh · 高")
        )

        // Zero regression on existing model names
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Neon (High)"))
        assertEquals("Gemini 4 Neon · 高", SessionCapabilities.formatCompactModelBadge("Gemini 4 Neon (High) · high"))
        assertEquals("Claude Opus 4.6 (Thinking)", SessionCapabilities.formatCompactModelBadge("Claude Opus 4.6 (Thinking)"))
        assertEquals("Gemini 4 Ultra", SessionCapabilities.formatCompactModelBadge("Gemini 4 Ultra"))
        assertEquals("GPT-6.2-Sol · 高", SessionCapabilities.formatCompactModelBadge("GPT-6.2-Sol · 高"))

        // Caret visibility gating: writable only (or aistudio)
        val writableMs = SessionCapabilities.ModelSettingsState(
            sessionId = "s-1",
            revision = "r1",
            scope = "session",
            effective = "next_turn",
            provider = "antigravity",
            currentModelId = "m1",
            currentThinking = "high",
            options = emptyList(),
            writable = true,
            availability = "available"
        )
        val readOnlyMs = writableMs.copy(writable = false, availability = "read_only")
        val unavailableMs = writableMs.copy(writable = false, availability = "unavailable")
        val writableButUnavailable = writableMs.copy(writable = true, availability = "unavailable")

        assertTrue(SessionCapabilities.canSwitchModelSelector(writableMs, "antigravity"))
        assertFalse(SessionCapabilities.canSwitchModelSelector(readOnlyMs, "antigravity"))
        assertFalse(SessionCapabilities.canSwitchModelSelector(unavailableMs, "antigravity"))
        assertFalse(SessionCapabilities.canSwitchModelSelector(writableButUnavailable, "antigravity"))
        assertFalse(SessionCapabilities.canSwitchModelSelector(null, "antigravity"))
        assertTrue(SessionCapabilities.canSwitchModelSelector(null, "aistudio"))
        assertTrue(SessionCapabilities.canSwitchModelSelector(readOnlyMs, "aistudio"))
    }

    @Test
    fun secondaryLeafBadgeAndZeroScaleFlowRemainActiveWhileRunningAndCalmWhenIdle() {
        val countsZero = SubagentCounts(active = 0, total = 0)
        val nestedCounts = SubagentCounts(active = 1, total = 3)

        assertTrue(shouldShowSubagentTopBadge(countsZero, isSecondarySession = true))
        assertFalse(shouldShowSubagentTopBadge(countsZero, isSecondarySession = false))
        assertTrue(shouldShowSubagentTopBadge(nestedCounts, isSecondarySession = true))

        assertTrue(isChatSessionRunning(chatStatus = "running", sessionStatus = "idle"))
        assertTrue(isChatSessionRunning(chatStatus = "idle", sessionStatus = "running"))
        assertTrue(
            isChatSessionRunning(
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = RunProgressModels.RunProgressSnapshot(status = "running")
            )
        )
        assertFalse(
            isChatSessionRunning(
                chatStatus = "idle",
                sessionStatus = "idle",
                runProgress = RunProgressModels.RunProgressSnapshot(status = "completed")
            )
        )

        // Leaf secondary badge omits redundant "子窗" text and retains full accessibility semantics
        val leafRunningSpec = SubagentRatioDisplay.resolveTextSpec(
            counts = countsZero,
            night = false,
            paper = false,
            ink = Color(0xFF0A1F1A),
            hierarchy = SubagentIconHierarchy.SECONDARY,
            secondarySessionRunning = true
        )
        assertEquals(SubagentIconHierarchy.SECONDARY, leafRunningSpec.hierarchy)
        assertEquals("", SubagentRatioDisplay.buildLabel(leafRunningSpec).text)
        assertEquals("子代理运行中", leafRunningSpec.contentDescription)

        val leafIdleSpec = SubagentRatioDisplay.resolveTextSpec(
            counts = countsZero,
            night = false,
            paper = false,
            ink = Color(0xFF0A1F1A),
            hierarchy = SubagentIconHierarchy.SECONDARY,
            secondarySessionRunning = false
        )
        assertEquals(SubagentIconHierarchy.SECONDARY, leafIdleSpec.hierarchy)
        assertEquals("", SubagentRatioDisplay.buildLabel(leafIdleSpec).text)
        assertEquals("子代理会话", leafIdleSpec.contentDescription)

        // Nested secondary keeps SECONDARY icon + active/total ratio
        val nestedSpec = SubagentRatioDisplay.resolveTextSpec(
            counts = nestedCounts,
            night = false,
            paper = false,
            ink = Color(0xFF0A1F1A),
            hierarchy = SubagentIconHierarchy.SECONDARY,
            secondarySessionRunning = true
        )
        assertEquals(SubagentIconHierarchy.SECONDARY, nestedSpec.hierarchy)
        assertEquals("1/3", SubagentRatioDisplay.buildLabel(nestedSpec).text)

        // Zero-scale traveling wave invariant across full 2π sweep for SECONDARY active state
        for (step in 0..36) {
            val phase = (2.0 * PI * step / 36).toFloat()
            val flow = resolveSubagentLightFlow(SubagentIconHierarchy.SECONDARY, active = true, phaseRadians = phase)
            assertEquals(1f, flow.left.scale, 0f)
            assertEquals(1f, flow.center.scale, 0f)
            assertEquals(1f, flow.right.scale, 0f)
        }
    }

    @Test
    fun subagentEmptyCardShowsLiveExecutionProgressAndFallbackCleanly() {
        val runningWithProgress = resolveSubagentEmptyCardSpec(
            sessionRunning = true,
            liveProgressTitle = "Checking commits between 94e05e4 and 19ff5d9 across worktrees",
            liveProgressDetail = "执行 · run_command · 已运行 1m12s",
            hasAction = true
        )
        assertEquals("子代理正在执行任务", runningWithProgress.statusTitle)
        assertEquals("Checking commits between 94e05e4 and 19ff5d9 across worktrees", runningWithProgress.bodyText)
        assertEquals("执行 · run_command · 已运行 1m12s", runningWithProgress.detailText)
        assertEquals("查看执行看板", runningWithProgress.actionLabel)
        assertEquals(SubagentIconHierarchy.SECONDARY, runningWithProgress.iconHierarchy)
        assertTrue(runningWithProgress.iconActive)
        assertTrue(runningWithProgress.usesLiveProgress)
        assertTrue(runningWithProgress.showAction)

        val idleWithoutProgress = resolveSubagentEmptyCardSpec(
            sessionRunning = false,
            liveProgressTitle = "   ",
            liveProgressDetail = "",
            hasAction = true
        )
        assertEquals("子代理暂无文字回复", idleWithoutProgress.statusTitle)
        assertEquals("子代理的中间步骤多为后台工具调用，完成后会回传摘要", idleWithoutProgress.bodyText)
        assertFalse(idleWithoutProgress.iconActive)
        assertFalse(idleWithoutProgress.usesLiveProgress)
        assertFalse(idleWithoutProgress.bodyText.contains("当前会话暂无可见正文"))

        // ChatProjection extraction picks full untruncated focus/headline + phase/tool/elapsed
        val projection = ChatProjection(
            sendingOperationId = null,
            activeDraft = WorkbenchModels.SessionDraft(sessionId = "sub-01"),
            activeSession = sampleSession(runHeadline = "fallback headline", turnStartedAt = "2026-11-30T07:00:00Z"),
            appUpdate = AppUpdater.AppUpdateUiState(),
            chatLoadedNonce = 0L,
            chatOpenNonce = 0L,
            chatStatus = "running",
            chatStatusExtra = "",
            connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
            currentTurnId = "turn-1",
            demoTools = false,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            hasOlderMessages = false,
            justSentNonce = 0L,
            landscapeMap = false,
            lastCompletedRunProgress = null,
            liveTools = emptyList(),
            loadingHistory = false,
            loadingHistoryHint = "",
            mapData = PocketModels.ConversationMapData(),
            modelSettings = null,
            modelSettingsConflict = null,
            modelSettingsError = null,
            modelSettingsLoading = false,
            modelSettingsSaving = false,
            nightMode = false,
            outlineLoading = false,
            pendingAttachments = emptyList(),
            planSteps = emptyList(),
            remoteOutline = null,
            runProgress = RunProgressModels.RunProgressSnapshot(
                status = "running",
                phase = "verification",
                focus = "Checking commits between 94e05e4 and HEAD for ISS-209 regression audit",
                turnStartedAt = "2026-11-30T07:00:00Z",
                activities = listOf(LiveToolActivity("a1", "git log", "running", "diff audit", null))
            ),
            sendControls = WorkbenchModels.resolveSendControls(
                capabilities = setOf("read"),
                writable = false,
                online = true,
                chatStatus = "running",
                currentTurnId = "turn-1",
                liveSteerAvailable = false
            ),
            sending = false,
            sessionContext = null,
            sessionTelemetry = null,
            sessionTelemetryAgentScope = "all",
            sessionTelemetryError = null,
            sessionTelemetryLoading = false,
            sessionTelemetryLoadingMore = false,
            steerConflict = null,
            streamCursorStatus = "",
            streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
            themePalette = "mint",
            useMapMode = false
        )
        val nowMs = PocketModels.parseIsoMs("2026-11-30T07:01:25Z")
        val (liveTitle, liveDetail) = resolveSubagentLiveProgressCardInfo(projection, sessionRunning = true, nowMs = nowMs)
        assertEquals("Checking commits between 94e05e4 and HEAD for ISS-209 regression audit", liveTitle)
        assertTrue(liveDetail.contains("验证"))
        assertTrue(liveDetail.contains("git log"))
        assertTrue(liveDetail.contains("已运行 1m25s"))
    }

    @Test
    fun runningSubagentWithoutCurrentTurnIdNeverEmitsFalseTurnSyncingAlarm() {
        val syncingModes = WorkbenchModels.parseSendModes(
            JSONObject()
                .put("wait", JSONObject().put("wireMode", "queue").put("supported", true).put("available", true))
                .put("immediate", JSONObject().put("wireMode", "steer").put("supported", true).put("available", false).put("reasonCode", "TURN_SYNCING"))
        )

        // 1. Running secondary subagent with sendModes TURN_SYNCING and empty currentTurnId -> NO false syncing warning
        val subagentRunning = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "",
            sendModes = syncingModes,
            isSecondarySession = true,
            hasLiveRunProgress = true
        )
        assertFalse(subagentRunning.canSteer)
        assertTrue(subagentRunning.canQueue)
        assertFalse("Running subagent must not show false '正在同步当前轮'", subagentRunning.steerReason.contains("正在同步当前轮"))
        assertEquals("当前回复完成后发送", subagentRunning.steerReason)
        assertTrue(subagentRunning.suppressComposerSteerHint)
        assertFalse(
            WorkbenchModels.shouldShowComposerSteerHint(
                sendMode = WorkbenchModels.SendActionKind.STEER,
                controls = subagentRunning,
                online = true
            )
        )

        // 2. Running subagent on legacy path (sendModes == null, no currentTurnId) -> NO false syncing warning
        val subagentLegacy = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "",
            sendModes = null,
            isSecondarySession = true,
            hasLiveRunProgress = false
        )
        assertFalse(subagentLegacy.steerReason.contains("正在同步当前轮"))
        assertEquals("当前回复完成后发送", subagentLegacy.steerReason)
        assertTrue(subagentLegacy.suppressComposerSteerHint)
        assertFalse(
            WorkbenchModels.shouldShowComposerSteerHint(
                sendMode = WorkbenchModels.SendActionKind.STEER,
                controls = subagentLegacy,
                online = true
            )
        )

        // 3. Any session already streaming live runProgress without currentTurnId -> NO false syncing warning
        val liveProgressNoTurn = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "",
            sendModes = syncingModes,
            isSecondarySession = false,
            hasLiveRunProgress = true
        )
        assertFalse(liveProgressNoTurn.steerReason.contains("正在同步当前轮"))
        assertTrue(liveProgressNoTurn.suppressComposerSteerHint)

        // 4. Genuine unknown / initial sync with no live progress still preserves real "正在同步当前轮" hint
        val realSyncing = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "unknown",
            currentTurnId = "",
            sendModes = syncingModes,
            isSecondarySession = true,
            hasLiveRunProgress = false
        )
        assertEquals("正在同步当前轮", realSyncing.steerReason)
        assertFalse(realSyncing.suppressComposerSteerHint)
        assertTrue(
            WorkbenchModels.shouldShowComposerSteerHint(
                sendMode = WorkbenchModels.SendActionKind.STEER,
                controls = realSyncing,
                online = true
            )
        )

        // 5. hasActiveLiveRunProgress distinguishes live running snapshots from completed snapshots
        assertTrue(
            hasActiveLiveRunProgress(
                runProgress = RunProgressModels.RunProgressSnapshot(status = "running", focus = "Syncing local secrets")
            )
        )
        assertFalse(
            hasActiveLiveRunProgress(
                runProgress = RunProgressModels.RunProgressSnapshot(status = "completed", focus = "Done")
            )
        )
    }

    @Test
    fun paperRenderPathRemainsStrictlyFreeOfGlassProbeHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val ink = JournalPaper.ink(night)
                for (running in listOf(false, true)) {
                    val counts = SubagentCounts(active = 0, total = 0)
                    SubagentRatioDisplay.resolveSurfaceSpec(
                        counts = counts,
                        night = night,
                        paper = true,
                        ink = ink,
                        secondarySessionRunning = running
                    )
                    val spec = SubagentRatioDisplay.resolveTextSpec(
                        counts = counts,
                        night = night,
                        paper = true,
                        ink = ink,
                        hierarchy = SubagentIconHierarchy.SECONDARY,
                        secondarySessionRunning = running
                    )
                    SubagentRatioDisplay.buildLabel(spec)
                    resolveSubagentEmptyCardSpec(
                        sessionRunning = running,
                        liveProgressTitle = "Running unit test verification",
                        liveProgressDetail = "验证 · gradlew",
                        hasAction = true
                    )
                }
            }
            assertEquals("Paper path must incur 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Static audit on Paper journal files & shared subagent badge file
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        for (relPath in listOf(
            "feature/journal/chat/JournalChatTopBar.kt",
            "feature/journal/chat/JournalTelemetryRuleBar.kt",
            "feature/journal/chat/JournalMessageStream.kt",
            "feature/workbench/SubagentRatioText.kt",
            "core/theme/SessionProjection.kt"
        )) {
            val src = File("src/main/kotlin/com/lumi/agentpocket/$relPath").readText().replace(comments, "")
            assertFalse("$relPath must have 0 LiquidGlass / GlassProbe calls", glassCall.containsMatchIn(src))
        }

        // Verify HistoryEmptyOverlay guards its Paper journalCard branch strictly before any liquidGlass call
        val widgetsSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/map/chat/ArchipelagoStreamWidgets.kt")
            .readText()
            .replace(comments, "")
        val overlayStart = widgetsSrc.indexOf("internal fun HistoryEmptyOverlay(")
        val overlayEnd = widgetsSrc.indexOf("internal fun PaperBookmarkJumpTab(")
        assertTrue(overlayStart >= 0 && overlayEnd > overlayStart)
        val overlayBody = widgetsSrc.substring(overlayStart, overlayEnd)
        val paperBranchIdx = overlayBody.indexOf("if (paper)")
        val journalCardIdx = overlayBody.indexOf(".journalCard(")
        val glassTierIdx = overlayBody.indexOf(".liquidGlassTier(")
        assertTrue("HistoryEmptyOverlay must route paper branch to journalCard before any liquidGlass call", paperBranchIdx in 0 until journalCardIdx && journalCardIdx < glassTierIdx)
    }
}
