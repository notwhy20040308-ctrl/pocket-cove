package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPortTest {

    // ---- 1. ChatSendModeArbitration ----

    @Test
    fun resolveEffectiveSendMode_coversOnlineOfflineSteerAvailabilityAndSecondaryWithoutTurnId() {
        val onlineSteerReady = matrix(canSelectSteer = true, canSteer = true, expectedTurnId = "turn-1")
        val onlineSteerUnavailable = matrix(canSelectSteer = false, canSteer = false, expectedTurnId = "")
        val offlineMatrix = matrix(canSelectSteer = false, canSteer = false, expectedTurnId = "")
        val secondaryNoTurnId = matrix(
            canSelectSteer = true,
            canSteer = false,
            expectedTurnId = "",
            immediateStartsNewTurn = false
        )
        val secondaryWithTurnId = matrix(
            canSelectSteer = true,
            canSteer = true,
            expectedTurnId = "turn-sub-9",
            immediateStartsNewTurn = false
        )
        val secondaryStartsNewTurn = matrix(
            canSelectSteer = true,
            canSteer = true,
            expectedTurnId = "",
            immediateStartsNewTurn = true
        )

        // Online + steer selectable -> keeps STEER
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.STEER,
                matrix = onlineSteerReady,
                online = true,
                isSecondarySession = false
            )
        )

        // Online + steer selectable + user picked QUEUE -> stays QUEUE
        assertEquals(
            WorkbenchModels.SendActionKind.QUEUE,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.QUEUE,
                matrix = onlineSteerReady,
                online = true,
                isSecondarySession = false,
                userPicked = true,
                initialWhenSteerAvailable = WorkbenchModels.SendActionKind.STEER
            )
        )

        // Online + steer selectable + NOT user picked -> promotes to initial default STEER
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.QUEUE,
                matrix = onlineSteerReady,
                online = true,
                isSecondarySession = false,
                userPicked = false,
                initialWhenSteerAvailable = WorkbenchModels.SendActionKind.STEER
            )
        )

        // Online + steer unavailable -> falls back to QUEUE
        val onlineFallback = ChatSendModeArbitration.resolve(
            preferred = WorkbenchModels.SendActionKind.STEER,
            matrix = onlineSteerUnavailable,
            online = true,
            isSecondarySession = false
        )
        assertEquals(WorkbenchModels.SendActionKind.QUEUE, onlineFallback.effectiveMode)
        assertTrue(onlineFallback.fellBackToQueue)
        assertFalse(onlineFallback.preservedOfflineDraftChoice)

        // Offline + user picked STEER -> preserves STEER choice along with draft
        val offlinePreserved = ChatSendModeArbitration.resolve(
            preferred = WorkbenchModels.SendActionKind.STEER,
            matrix = offlineMatrix,
            online = false,
            isSecondarySession = false,
            userPicked = true
        )
        assertEquals(WorkbenchModels.SendActionKind.STEER, offlinePreserved.effectiveMode)
        assertTrue(offlinePreserved.preservedOfflineDraftChoice)
        assertFalse(offlinePreserved.fellBackToQueue)

        // Offline + NOT user picked STEER -> falls back to QUEUE
        val offlineUnpicked = ChatSendModeArbitration.resolve(
            preferred = WorkbenchModels.SendActionKind.STEER,
            matrix = offlineMatrix,
            online = false,
            isSecondarySession = false,
            userPicked = false
        )
        assertEquals(WorkbenchModels.SendActionKind.QUEUE, offlineUnpicked.effectiveMode)
        assertTrue(offlineUnpicked.fellBackToQueue)

        // Offline + preferred QUEUE -> stays QUEUE
        assertEquals(
            WorkbenchModels.SendActionKind.QUEUE,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.QUEUE,
                matrix = offlineMatrix,
                online = false,
                isSecondarySession = false
            )
        )

        // Secondary/subagent session online WITHOUT turnId -> falls back to QUEUE even if canSelectSteer=true
        val subagentNoTurn = ChatSendModeArbitration.resolve(
            preferred = WorkbenchModels.SendActionKind.STEER,
            matrix = secondaryNoTurnId,
            online = true,
            isSecondarySession = true
        )
        assertEquals(WorkbenchModels.SendActionKind.QUEUE, subagentNoTurn.effectiveMode)
        assertTrue(subagentNoTurn.fellBackToQueue)
        assertTrue(subagentNoTurn.blockedBySecondaryWithoutTurnId)

        // Same matrix on a PRIMARY session keeps STEER pre-selection
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.STEER,
                matrix = secondaryNoTurnId,
                online = true,
                isSecondarySession = false
            )
        )

        // Secondary/subagent session WITH active steerable turnId -> allows STEER
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.STEER,
                matrix = secondaryWithTurnId,
                online = true,
                isSecondarySession = true
            )
        )

        // Secondary/subagent session with immediateStartsNewTurn=true -> allows STEER even with blank turnId
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.STEER,
                matrix = secondaryStartsNewTurn,
                online = true,
                isSecondarySession = true
            )
        )

        // Integration check against WorkbenchModels.resolveSendControls for running subagent with no turnId
        val realSubagentMatrix = WorkbenchModels.resolveSendControls(
            capabilities = setOf("send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "",
            isSecondarySession = true,
            hasLiveRunProgress = true
        )
        assertTrue(realSubagentMatrix.canSelectSteer)
        assertFalse(realSubagentMatrix.canSteer)
        assertEquals(
            WorkbenchModels.SendActionKind.QUEUE,
            ChatSendModeArbitration.resolveEffectiveSendMode(
                preferred = WorkbenchModels.SendActionKind.STEER,
                matrix = realSubagentMatrix,
                online = true,
                isSecondarySession = true
            )
        )
    }

    // ---- 2. ChatEditBannerCoordinator ----

    @Test
    fun editBannerCoordinator_handlesStartReEditStartQuoteToggleCancelAndSubmitTransitions() {
        val pendingNode = turnNode(id = "t-pending", text = "等待回执", status = "sending", opId = "op-123")
        val pendingOutcome = ChatEditBannerCoordinator.startReEdit(
            sessionId = "sess-A",
            node = pendingNode,
            canInPlaceEdit = true
        )
        assertEquals(
            ChatReEditTransition.PollReceipt(operationId = "op-123", shouldUntuckBottom = true),
            pendingOutcome
        )

        val sentNode = turnNode(id = "t-sent", text = "原始提问", status = "final")
        val inPlaceOutcome = ChatEditBannerCoordinator.startReEdit(
            sessionId = "sess-A",
            node = sentNode,
            canInPlaceEdit = true,
            preferInPlace = true
        )
        assertTrue(inPlaceOutcome is ChatReEditTransition.EnterBanner)
        val inPlaceBanner = (inPlaceOutcome as ChatReEditTransition.EnterBanner).banner
        assertTrue(inPlaceBanner.inPlace)
        assertTrue(inPlaceBanner.alreadySent)
        assertEquals("原始提问", inPlaceOutcome.draftText)
        assertTrue(inPlaceOutcome.shouldUntuckBottom)

        // Toggle INPLACE_EDIT -> RE_EDIT -> INPLACE_EDIT
        val toggledToReEdit = ChatEditBannerCoordinator.toggleInPlaceEdit(inPlaceBanner, canInPlaceEdit = true)
        assertTrue(toggledToReEdit is ChatEditBannerState.ReEdit && !toggledToReEdit.inPlace)
        val toggledBack = ChatEditBannerCoordinator.toggleInPlaceEdit(toggledToReEdit, canInPlaceEdit = true)
        assertTrue(toggledBack is ChatEditBannerState.ReEdit && toggledBack.inPlace)

        // Rejected turn cannot enter INPLACE_EDIT even when preferInPlace=true
        val rejectedNode = turnNode(id = "t-rej", text = "被拒消息", status = "rejected")
        val rejectedOutcome = ChatEditBannerCoordinator.startReEdit(
            sessionId = "sess-A",
            node = rejectedNode,
            canInPlaceEdit = true,
            preferInPlace = true
        ) as ChatReEditTransition.EnterBanner
        assertFalse(rejectedOutcome.banner.inPlace)
        assertFalse(rejectedOutcome.banner.alreadySent)
        assertEquals(
            rejectedOutcome.banner,
            ChatEditBannerCoordinator.toggleInPlaceEdit(rejectedOutcome.banner, canInPlaceEdit = true)
        )

        // Quote strips newlines and truncates preview cleanly
        val longQuoteNode = turnNode(
            id = "t-quote",
            text = "第一行结论\n第二行详细解释" + "A".repeat(80),
            status = "final"
        )
        val quoteOutcome = ChatEditBannerCoordinator.startQuote("sess-A", longQuoteNode)
        assertTrue(quoteOutcome.shouldUntuckBottom)
        assertFalse(quoteOutcome.banner.previewText.contains('\n'))
        assertTrue(quoteOutcome.banner.previewText.length <= ChatEditBannerCoordinator.QUOTE_PREVIEW_MAX_CHARS + 1)

        // Cancel transitions any banner back to None
        assertEquals(ChatEditBannerState.None, ChatEditBannerCoordinator.cancelEditBanner(inPlaceBanner))
        assertEquals(ChatEditBannerState.None, ChatEditBannerCoordinator.cancelEditBanner(quoteOutcome.banner))
        assertEquals(ChatEditBannerState.None, ChatEditBannerCoordinator.cancelEditBanner(ChatEditBannerState.None))

        // ComposerBanner round-trip fidelity
        val legacyInPlace = ChatEditBannerCoordinator.toComposerBanner(inPlaceBanner)
        assertNotNull(legacyInPlace)
        assertEquals(ComposerBannerKind.INPLACE_EDIT, legacyInPlace!!.kind)
        val restored = ChatEditBannerCoordinator.fromComposerBanner(legacyInPlace)
        assertTrue(restored is ChatEditBannerState.ReEdit && restored.inPlace && restored.turnId == "t-sent")
        assertNull(ChatEditBannerCoordinator.toComposerBanner(ChatEditBannerState.None))
        assertEquals(ChatEditBannerState.None, ChatEditBannerCoordinator.fromComposerBanner(null))
    }

    @Test
    fun resolveSubmitPayload_enforcesAntiDuplicateSubmitSessionIsolationAndFormatting() {
        val sentReEdit = ChatEditBannerState.ReEdit(
            sessionId = "sess-A",
            turnId = "t-1",
            originalText = "原始问题",
            turnStatus = "final",
            inPlace = false
        )
        val inPlaceReEdit = sentReEdit.copy(inPlace = true)
        val rejectedReEdit = sentReEdit.copy(turnStatus = "rejected")
        val quoteBanner = ChatEditBannerState.Quote(
            sessionId = "sess-A",
            turnId = "t-2",
            originalText = "助手回复\n第二行",
            previewText = "助手回复 第二行"
        )

        // 1. In-flight guard prevents duplicate submissions across every banner state
        val inFlightReject = ChatEditBannerCoordinator.resolveSubmitPayload(
            banner = ChatEditBannerState.None,
            currentSessionId = "sess-A",
            rawText = "你好",
            actionKind = WorkbenchModels.SendActionKind.QUEUE,
            inFlight = true
        )
        assertEquals(
            ChatSubmitPayload.Reject(
                reason = ChatSubmitRejectReason.IN_FLIGHT,
                toast = ChatEditBannerCoordinator.TOAST_IN_FLIGHT
            ),
            inFlightReject
        )

        // 2. RE_EDIT of already-sent turn rejects identical text (with whitespace) to prevent duplicate send
        val unchangedReject = ChatEditBannerCoordinator.resolveSubmitPayload(
            banner = sentReEdit,
            currentSessionId = "sess-A",
            rawText = "  原始问题  ",
            actionKind = WorkbenchModels.SendActionKind.QUEUE
        )
        assertEquals(
            ChatSubmitPayload.Reject(
                reason = ChatSubmitRejectReason.UNCHANGED_ALREADY_SENT,
                toast = ChatEditBannerCoordinator.TOAST_UNCHANGED_ALREADY_SENT
            ),
            unchangedReject
        )

        // 3. RE_EDIT of already-sent turn with modified text succeeds
        assertEquals(
            ChatSubmitPayload.SendMessage(
                text = "修改后的问题",
                wireMode = "steer",
                actionKind = WorkbenchModels.SendActionKind.STEER,
                clearBannerOnSuccess = true
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = sentReEdit,
                currentSessionId = "sess-A",
                rawText = "修改后的问题",
                actionKind = WorkbenchModels.SendActionKind.STEER
            )
        )

        // 4. RE_EDIT of rejected (unsent) turn allows resending identical text
        assertEquals(
            ChatSubmitPayload.SendMessage(
                text = "原始问题",
                wireMode = "queue",
                actionKind = WorkbenchModels.SendActionKind.QUEUE,
                clearBannerOnSuccess = true
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = rejectedReEdit,
                currentSessionId = "sess-A",
                rawText = "原始问题",
                actionKind = WorkbenchModels.SendActionKind.QUEUE
            )
        )

        // 5. INPLACE_EDIT rejects blank text and trims valid text
        assertEquals(
            ChatSubmitPayload.Reject(
                reason = ChatSubmitRejectReason.EMPTY_INPLACE_EDIT,
                toast = ChatEditBannerCoordinator.TOAST_EMPTY_INPLACE_EDIT
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = inPlaceReEdit,
                currentSessionId = "sess-A",
                rawText = "   ",
                actionKind = WorkbenchModels.SendActionKind.QUEUE
            )
        )
        assertEquals(
            ChatSubmitPayload.InPlaceEdit(
                turnId = "t-1",
                text = "重跑文本",
                clearDraftOnSuccess = true,
                clearBannerOnSuccess = true
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = inPlaceReEdit,
                currentSessionId = "sess-A",
                rawText = "  重跑文本  ",
                actionKind = WorkbenchModels.SendActionKind.QUEUE
            )
        )

        // 6. QUOTE prepends quote block and handles empty body cleanly
        assertEquals(
            ChatSubmitPayload.SendMessage(
                text = "> 引用：助手回复 第二行\n\n继续展开",
                wireMode = "steer",
                actionKind = WorkbenchModels.SendActionKind.STEER,
                clearBannerOnSuccess = true
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = quoteBanner,
                currentSessionId = "sess-A",
                rawText = "  继续展开  ",
                actionKind = WorkbenchModels.SendActionKind.STEER
            )
        )
        assertEquals(
            ChatSubmitPayload.SendMessage(
                text = "",
                wireMode = "queue",
                actionKind = WorkbenchModels.SendActionKind.QUEUE,
                clearBannerOnSuccess = true
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = quoteBanner,
                currentSessionId = "sess-A",
                rawText = "   ",
                actionKind = WorkbenchModels.SendActionKind.QUEUE
            )
        )

        // 7. Cross-session isolation ignores banner from sess-A when submitting in sess-B
        assertEquals(
            ChatSubmitPayload.SendMessage(
                text = "发往会话 B",
                wireMode = "queue",
                actionKind = WorkbenchModels.SendActionKind.QUEUE,
                clearBannerOnSuccess = false
            ),
            ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = quoteBanner,
                currentSessionId = "sess-B",
                rawText = "发往会话 B",
                actionKind = WorkbenchModels.SendActionKind.QUEUE
            )
        )
    }

    // ---- 3. ChatChromeTuckPolicy (Full 2^3 boolean truth table) ----

    @Test
    fun resolveBottomChromeTuckLock_coversAllEightBooleanCombinationsAndAutoUntuck() {
        val booleans = listOf(false, true)
        var checkedCases = 0
        for (imeVisible in booleans) {
            for (composerFocused in booleans) {
                for (hasActiveEditBanner in booleans) {
                    val expectedLocked = imeVisible || composerFocused || hasActiveEditBanner
                    assertEquals(
                        "Lock mismatch for ime=$imeVisible, focus=$composerFocused, banner=$hasActiveEditBanner",
                        expectedLocked,
                        ChatChromeTuckPolicy.resolveBottomChromeTuckLock(
                            imeVisible = imeVisible,
                            composerFocused = composerFocused,
                            hasActiveEditBanner = hasActiveEditBanner
                        )
                    )
                    assertEquals(
                        expectedLocked,
                        ChatChromeTuckPolicy.shouldAutoUntuckBottom(
                            isBottomTucked = true,
                            imeVisible = imeVisible,
                            composerFocused = composerFocused,
                            hasActiveEditBanner = hasActiveEditBanner
                        )
                    )
                    assertFalse(
                        ChatChromeTuckPolicy.shouldAutoUntuckBottom(
                            isBottomTucked = false,
                            imeVisible = imeVisible,
                            composerFocused = composerFocused,
                            hasActiveEditBanner = hasActiveEditBanner
                        )
                    )
                    checkedCases++
                }
            }
        }
        assertEquals(8, checkedCases)

        // Reconcile preserves top tuck while untucking locked bottom
        val bothTucked = ImmersiveChromeState(topSide = ChromeTuckSide.LEFT, bottomSide = ChromeTuckSide.RIGHT)
        val untuckedBottomOnly = ChatChromeTuckPolicy.reconcileChromeState(
            current = bothTucked,
            pureReadingMode = false,
            useMapMode = false,
            bottomTuckLocked = true
        )
        assertEquals(ChromeTuckSide.LEFT, untuckedBottomOnly.topSide)
        assertEquals(ChromeTuckSide.NONE, untuckedBottomOnly.bottomSide)

        // Pure reading or map mode untucks both top and bottom
        val untuckedReading = ChatChromeTuckPolicy.reconcileChromeState(
            current = bothTucked,
            pureReadingMode = true,
            useMapMode = false,
            bottomTuckLocked = false
        )
        assertFalse(untuckedReading.isAnyTucked)

        val untuckedMap = ChatChromeTuckPolicy.reconcileChromeState(
            current = bothTucked,
            pureReadingMode = false,
            useMapMode = true,
            bottomTuckLocked = false
        )
        assertFalse(untuckedMap.isAnyTucked)

        assertTrue(ChatChromeTuckPolicy.resolveTopChromeTuckEnabled(pureReadingMode = false, useMapMode = false, showHeaderMenu = false))
        assertFalse(ChatChromeTuckPolicy.resolveTopChromeTuckEnabled(pureReadingMode = false, useMapMode = false, showHeaderMenu = true))
        assertTrue(ChatChromeTuckPolicy.resolveBottomChromeTuckEnabled(pureReadingMode = false, useMapMode = false, bottomTuckLocked = false))
        assertFalse(ChatChromeTuckPolicy.resolveBottomChromeTuckEnabled(pureReadingMode = false, useMapMode = false, bottomTuckLocked = true))
    }

    // ---- 4. ChatPortActions & ChatPortOrchestrator End-to-End ----

    @Test
    fun chatPortOrchestrator_coordinatesSendModeBannerChromeAndDispatchActions() {
        val dispatched = mutableListOf<PocketIntent>()
        var acceptSend = true
        val actions = ChatPortActions.fromDispatch { intent ->
            dispatched += intent
            when (intent) {
                is PocketIntent.SelectSendMode -> true
                is PocketIntent.Send -> acceptSend
                is PocketIntent.EditTurnAndResend -> acceptSend
                else -> true
            }
        }

        val session = sampleSession(
            id = "codex:sess-1",
            capabilities = setOf("send", "steer", "editAndResend", "modelSettings")
        )
        val initialProjection = sampleProjection(
            session = session,
            online = true,
            sendControls = matrix(canSelectSteer = true, canSteer = true, expectedTurnId = "turn-1")
        )
        val continuity = ChatContinuity()
        val resources = FakeChatResources(defaultWhenSteer = WorkbenchModels.SendActionKind.QUEUE)

        val orchestrator = ChatPortOrchestrator(
            sessionId = session.id,
            resources = resources,
            continuity = continuity,
            initialState = initialProjection,
            initialActions = actions
        )

        // Select STEER -> persists across transient offline
        assertTrue(orchestrator.selectSendMode(WorkbenchModels.SendActionKind.STEER))
        assertEquals(WorkbenchModels.SendActionKind.STEER, orchestrator.sendMode)
        assertTrue(continuity.userPickedSendMode.value)
        assertTrue(dispatched.any { it == PocketIntent.ClearSteerConflict })

        orchestrator.syncHostInputs(
            state = sampleProjection(
                session = session,
                online = false,
                sendControls = matrix(canSelectSteer = false, canSteer = false, expectedTurnId = "")
            ),
            actions = actions,
            imeVisible = false
        )
        orchestrator.reconcileSendMode()
        assertEquals(WorkbenchModels.SendActionKind.STEER, orchestrator.sendMode)

        // Tuck bottom, then startReEdit -> untucks bottom, sets draft & banner
        orchestrator.onBottomChromeSideChange(ChromeTuckSide.RIGHT)
        assertTrue(orchestrator.chromeState.isBottomTucked)

        val node = turnNode(id = "turn-edit-1", text = "原问题", status = "final")
        orchestrator.startReEdit(node)
        assertFalse(orchestrator.chromeState.isBottomTucked)
        assertTrue(orchestrator.activeBanner is ChatEditBannerState.ReEdit)
        assertTrue(orchestrator.bottomTuckLocked)
        assertTrue(dispatched.any { it == PocketIntent.UpdateDraft("原问题") })

        // In-flight sending blocks submitDraft with toast (anti-duplicate submit)
        orchestrator.syncHostInputs(
            state = sampleProjection(
                session = session,
                online = true,
                sendControls = matrix(canSelectSteer = true, canSteer = true, expectedTurnId = "turn-1"),
                sending = true
            ),
            actions = actions,
            imeVisible = false
        )
        assertFalse(orchestrator.submitDraft("更新后的问题"))
        assertTrue(dispatched.any { it == PocketIntent.Toast(ChatEditBannerCoordinator.TOAST_IN_FLIGHT) })

        // Sending clears -> InPlaceEdit succeeds and clears draft + banner
        orchestrator.syncHostInputs(
            state = initialProjection,
            actions = actions,
            imeVisible = false
        )
        assertTrue(orchestrator.submitDraft("  更新后的问题  "))
        assertEquals(ChatEditBannerState.None, orchestrator.activeBanner)
        assertNull(continuity.composerBanner.value)
        assertTrue(dispatched.any { it == PocketIntent.EditTurnAndResend("turn-edit-1", "更新后的问题") })
        assertTrue(dispatched.any { it == PocketIntent.UpdateDraft("") })

        // IME open -> close triggers clear-focus signal exactly once
        assertFalse(orchestrator.onImeVisibilityChanged(false))
        assertFalse(orchestrator.onImeVisibilityChanged(true))
        assertTrue(orchestrator.bottomTuckLocked)
        assertTrue(orchestrator.onImeVisibilityChanged(false))
        assertFalse(orchestrator.onImeVisibilityChanged(false))

        // Snapshot exposes derived capabilities & B0 pulse
        val snap = orchestrator.snapshot
        assertEquals(session.id, snap.sessionId)
        assertTrue(snap.canInPlaceEdit)
        assertTrue(snap.hasModelSettings)
        assertEquals(B0PulsePhase.IDLE, snap.ambientPulse.phase)

        // Subagent dashboard fallback routes to MODEL_SETTINGS_SHEET + refreshStatus when no subagents/progress
        assertEquals(ChatSubagentDashboardTarget.MODEL_SETTINGS_SHEET, orchestrator.openSubagentDashboard())
        assertTrue(continuity.showModelSettingsSheet.value)
        assertTrue(dispatched.any { it == PocketIntent.RefreshStatus })
    }

    // ---- 5. Static Architecture Audit (Pure Headless Invariant) ----

    @Test
    fun corePortDirectory_hasZeroVisualSkinCouplingReferences() {
        val portDir = File("src/main/kotlin/com/lumi/agentpocket/core/port")
        assertTrue("Expected core/port directory to exist at ${portDir.absolutePath}", portDir.isDirectory)

        val ktFiles = portDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(
            "Expected ChatPort.kt and ChatSharedOrchestrator.kt in core/port/",
            ktFiles.map { it.name }.containsAll(listOf("ChatPort.kt", "ChatSharedOrchestrator.kt"))
        )

        val forbiddenTokens = listOf(
            "LocalPaperJournal",
            "DreamColors",
            "JournalPaper",
            "GlassProbe",
            "androidx.compose.material3",
            "com.kyant.backdrop"
        )
        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            val text = file.readText()
            for (token in forbiddenTokens) {
                if (text.contains(token)) {
                    violations += "${file.name} references forbidden skin token '$token'"
                }
            }
        }
        assertTrue(
            "Pure Headless invariant violated in core/port/:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun fromCallbacks_wiresOrchestratorActionsAndComposerBannerBridge() {
        val events = mutableListOf<String>()
        val actions = ChatPortActions.fromCallbacks(
            onSelectSendMode = { kind -> events += "mode:${kind.wireMode}"; true },
            onClearSteerConflict = { events += "clearConflict" },
            onSend = { text, mode -> events += "send:$mode:$text"; true },
            onUpdateDraft = { text -> events += "draft:$text" },
            onEditTurnAndResend = { id, text -> events += "edit:$id:$text"; true },
            onPollReceipt = { op -> events += "poll:$op" },
            onRefreshStatus = { events += "refreshStatus" },
            onToast = { msg -> events += "toast:$msg" }
        )

        val session = sampleSession(
            id = "codex:cb-1",
            capabilities = setOf("send", "steer", "editAndResend")
        )
        val projection = sampleProjection(
            session = session,
            online = true,
            sendControls = matrix(canSelectSteer = true, canSteer = true, expectedTurnId = "turn-cb-1")
        )
        val continuity = ChatContinuity()
        val orchestrator = ChatPortOrchestrator(
            sessionId = session.id,
            resources = FakeChatResources(),
            continuity = continuity,
            initialState = projection,
            initialActions = actions
        )

        assertTrue(orchestrator.selectSendMode(WorkbenchModels.SendActionKind.STEER))
        val pendingNode = turnNode(id = "t-p", text = "等待", status = "sending", opId = "op-9")
        orchestrator.startReEdit(pendingNode)
        val sentNode = turnNode(id = "t-1", text = "旧消息", status = "final")
        orchestrator.startReEdit(sentNode)
        assertEquals(ComposerBannerKind.INPLACE_EDIT, orchestrator.activeComposerBanner?.kind)
        assertTrue(orchestrator.submitDraft("新消息"))
        assertNull(orchestrator.activeComposerBanner)

        orchestrator.startQuote(turnNode(id = "t-2", text = "回复内容", status = "final"))
        assertEquals(ComposerBannerKind.QUOTE, orchestrator.activeComposerBanner?.kind)
        assertTrue(orchestrator.submitDraft("追问"))
        assertNull(orchestrator.activeComposerBanner)

        orchestrator.openSubagentDashboard()

        assertTrue(events.contains("mode:steer"))
        assertTrue(events.contains("clearConflict"))
        assertTrue(events.contains("poll:op-9"))
        assertTrue(events.contains("draft:旧消息"))
        assertTrue(events.contains("edit:t-1:新消息"))
        assertTrue(events.contains("draft:"))
        assertTrue(events.contains("send:steer:> 引用：回复内容\n\n追问"))
        assertTrue(events.contains("refreshStatus"))
    }

    @Test
    fun dualChatScreens_wireRememberChatPortOrchestratorAndDecoupleLocalPaperJournal() {
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val archipelagoSrc = File(root, "feature/map/ArchipelagoChatScreen.kt").readText()
        val journalSrc = File(root, "feature/journal/JournalChatScreen.kt").readText()

        for ((name, src) in listOf(
            "ArchipelagoChatScreen.kt" to archipelagoSrc,
            "JournalChatScreen.kt" to journalSrc
        )) {
            assertTrue("$name must mount rememberChatPortOrchestrator", src.contains("rememberChatPortOrchestrator("))
            assertFalse("$name must not duplicate subagentNowMs clock", src.contains("subagentNowMs"))
            assertFalse("$name must not duplicate resolveSubagentLiveProgressCardInfo", src.contains("resolveSubagentLiveProgressCardInfo("))
            assertFalse("$name must not duplicate isBottomChromeTuckLocked", src.contains("isBottomChromeTuckLocked("))
            assertFalse("$name must not duplicate ComposerBannerLogic", src.contains("ComposerBannerLogic."))
            assertFalse("$name must not duplicate sawImeVisible", src.contains("sawImeVisible"))
        }

        assertFalse(
            "ArchipelagoChatScreen.kt must not read LocalPaperJournal.current directly; use ChatSurfaces.isPaperSurface",
            archipelagoSrc.contains("LocalPaperJournal.current")
        )
        assertTrue(
            "ArchipelagoChatScreen.kt should resolve paper mode from surfaces.isPaperSurface",
            archipelagoSrc.contains("surfaces.isPaperSurface")
        )
        assertFalse(
            "JournalChatScreen.kt must delegate draft submission to orchestrator instead of submitJournalDraft",
            journalSrc.contains("submitJournalDraft(")
        )
        assertTrue(GlassChatSurfaces.isPaperSurface.not())
        assertTrue(JournalChatSurfaces.isPaperSurface)
    }

    // ---- Helpers ----

    private fun matrix(
        canQueue: Boolean = true,
        canSteer: Boolean,
        canSelectSteer: Boolean,
        expectedTurnId: String,
        immediateStartsNewTurn: Boolean = false
    ) = WorkbenchModels.SendControlMatrix(
        canQueue = canQueue,
        queueReason = "",
        canSteer = canSteer,
        canSelectSteer = canSelectSteer,
        steerDeclared = canSelectSteer || canSteer,
        steerReason = "",
        canInterruptTurn = false,
        canEmergencyStop = false,
        canCancelQueued = false,
        expectedTurnId = expectedTurnId,
        immediateStartsNewTurn = immediateStartsNewTurn
    )

    private fun turnNode(
        id: String,
        text: String,
        status: String,
        role: String = "user",
        opId: String = ""
    ) = PocketModels.TurnNode().apply {
        this.id = id
        this.role = role
        this.fullText = text
        this.status = status
        this.operationId = opId
    }

    private fun sampleSession(
        id: String,
        agent: String = "codex",
        capabilities: Set<String> = emptySet(),
        sessionKind: String = "primary",
        parentSessionId: String = ""
    ) = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = "Test Session",
        preview = "",
        status = "idle",
        updatedAt = "",
        accountRef = "",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = sessionKind,
        modelId = "",
        timestampMs = 0L,
        writable = true,
        capabilities = capabilities,
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "proj-1",
        projectName = "AgentPocket",
        parentSessionId = parentSessionId
    )

    private fun sampleProjection(
        session: SessionProjection,
        online: Boolean,
        sendControls: WorkbenchModels.SendControlMatrix,
        sending: Boolean = false
    ) = ChatProjection(
        sendingOperationId = if (sending) "op-active" else null,
        activeDraft = WorkbenchModels.SessionDraft(sessionId = session.id),
        activeSession = session,
        appUpdate = AppUpdater.AppUpdateUiState(),
        chatLoadedNonce = 1L,
        chatOpenNonce = 1L,
        chatStatus = "idle",
        chatStatusExtra = "",
        connMeta = ConnectionProjection(online = online, stale = !online, via = "lan"),
        currentTurnId = sendControls.expectedTurnId,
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
        runProgress = null,
        sendControls = sendControls,
        sending = sending,
        sessionContext = null,
        sessionTelemetry = null,
        sessionTelemetryAgentScope = "",
        sessionTelemetryError = null,
        sessionTelemetryLoading = false,
        sessionTelemetryLoadingMore = false,
        steerConflict = null,
        streamCursorStatus = "",
        streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
        themePalette = "frost",
        useMapMode = false
    )

    private class FakeChatResources(
        private val defaultWhenSteer: WorkbenchModels.SendActionKind = WorkbenchModels.SendActionKind.QUEUE
    ) : ChatResources {
        override fun initialMode(canSteer: Boolean): WorkbenchModels.SendActionKind =
            if (canSteer) defaultWhenSteer else WorkbenchModels.SendActionKind.QUEUE
        override fun camera(): String = ""
        override fun saveCamera(value: String) {}
        override fun thumbnail(url: String): android.graphics.Bitmap? = null
        override fun attachment(url: String): File = File("unused")
        override fun children(): List<PocketModels.SessionItem> = emptyList()
        override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView =
            throw UnsupportedOperationException("Not used in headless unit test")
    }
}
