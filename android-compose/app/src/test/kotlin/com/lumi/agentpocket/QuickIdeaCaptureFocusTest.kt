package com.lumi.agentpocket

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-229 regression suite for P14 handle-anchored non-modal quick-capture sticky note:
 * - Spatial handle-side anchoring, safe top/composer clamping, and temporary IME lift/return.
 * - Equal-peer dual-input focus arbitration & host IME-dismiss non-interference.
 * - 3-stage auto-dock lifecycle (Active -> Idle 10s/15s -> Expiring 3s @ 0.56f + 2x 6dp nudge -> Docked)
 *   with Reduce Motion degradation, touch reset, and pending-draft handle bead.
 * - Edge-directed horizontal swipe-to-dock (>= 48dp) for both left and right handles.
 * - Dual-skin & architecture guards: zero Dialog/scrim, zero LocalPaperJournal in feature/ui,
 *   neutral FLOATING_GEM for Liquid Glass, and strictly 0 GlassProbe hits for Paper Journal.
 */
class QuickIdeaCaptureFocusTest {

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText(Charsets.UTF_8)

    @Test
    fun anchoredGeometryAlignsToHandleSideClampsSafelyAndAvoidsKeyboardTemporarily() {
        val density = 3f
        val viewportW = 390f * density
        val viewportH = 844f * density
        val safeTop = 96f * density
        val safeBottom = 710f * density
        val chatBottom = 120f * density
        val cardH = 144f * density

        // 1. Horizontal anchoring: 16dp edge inset (P-1JK clears visible 7.5~11dp ear handle), 82% width clamped to [248dp, 340dp], breathing lane
        assertEquals(16f, QUICK_NOTE_EDGE_MARGIN_DP, 0.01f)
        val leftMid = resolveQuickNoteAnchoredGeometry(
            leftSide = true,
            handleCenterYPx = 420f * density,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            chatBottomPx = chatBottom,
            imeBottomPx = 0f,
            cardHeightPx = cardH,
            density = density,
        )
        val rightMid = resolveQuickNoteAnchoredGeometry(
            leftSide = false,
            handleCenterYPx = 420f * density,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            chatBottomPx = chatBottom,
            imeBottomPx = 0f,
            cardHeightPx = cardH,
            density = density,
        )
        assertEquals(390f * 0.82f * density, leftMid.widthPx, 0.5f)
        assertEquals(16f * density, leftMid.leftPx, 0.5f)
        assertTrue("Left-anchored note leaves opposite breathing channel", viewportW - leftMid.rightPx >= 50f * density)
        assertEquals(viewportW - 16f * density - rightMid.widthPx, rightMid.leftPx, 0.5f)
        assertTrue("Right-anchored note leaves opposite breathing channel", rightMid.leftPx >= 50f * density)
        assertEquals(420f * density - cardH / 2f, leftMid.topPx, 0.5f)
        assertFalse(leftMid.imeAvoidanceActive)

        // Width min/max bounds across narrow and wide viewports
        val narrow = resolveQuickNoteAnchoredGeometry(
            leftSide = true, handleCenterYPx = 360f * density,
            viewportWidthPx = 290f * density, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = 0f, cardHeightPx = cardH, density = density,
        )
        val wide = resolveQuickNoteAnchoredGeometry(
            leftSide = false, handleCenterYPx = 360f * density,
            viewportWidthPx = 500f * density, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = 0f, cardHeightPx = cardH, density = density,
        )
        assertEquals(248f * density, narrow.widthPx, 0.5f)
        assertEquals(340f * density, wide.widthPx, 0.5f)

        // 2. Vertical top & bottom clamping (never overlaps top bar or bottom chat composer)
        val clampedTop = resolveQuickNoteAnchoredGeometry(
            leftSide = true, handleCenterYPx = 40f * density,
            viewportWidthPx = viewportW, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = 0f, cardHeightPx = cardH, density = density,
        )
        assertEquals((96f + 10f) * density, clampedTop.topPx, 0.5f)

        val clampedBottom = resolveQuickNoteAnchoredGeometry(
            leftSide = false, handleCenterYPx = 760f * density,
            viewportWidthPx = viewportW, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = 0f, cardHeightPx = cardH, density = density,
        )
        val expectedMaxBottom = minOf(safeBottom, viewportH - chatBottom - 12f * density)
        assertEquals(expectedMaxBottom - cardH, clampedBottom.topPx, 0.5f)
        assertTrue("Note bottom must clear chat composer by >= 12dp", clampedBottom.topPx + cardH <= viewportH - chatBottom - 12f * density + 0.5f)

        // 3. Keyboard temporary avoidance: lifts only when IME covers bottom, never crosses top bar, returns on close
        val imeHeight = 310f * density
        val imeTopLimit = viewportH - imeHeight - 10f * density
        val liftedForIme = resolveQuickNoteAnchoredGeometry(
            leftSide = false, handleCenterYPx = 640f * density,
            viewportWidthPx = viewportW, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = imeHeight, cardHeightPx = cardH, density = density,
        )
        assertTrue("Covered lower note must lift above IME", liftedForIme.imeAvoidanceActive)
        assertEquals(imeTopLimit - cardH, liftedForIme.topPx, 0.5f)
        assertEquals(clampedBottom.restingTopPx, liftedForIme.restingTopPx, 0.5f)

        val highNoteUnmoved = resolveQuickNoteAnchoredGeometry(
            leftSide = true, handleCenterYPx = 240f * density,
            viewportWidthPx = viewportW, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = imeHeight, cardHeightPx = cardH, density = density,
        )
        assertFalse("High note already clear of IME must stay anchored", highNoteUnmoved.imeAvoidanceActive)
        assertEquals(highNoteUnmoved.restingTopPx, highNoteUnmoved.topPx, 0.5f)

        val extremeIme = resolveQuickNoteAnchoredGeometry(
            leftSide = true, handleCenterYPx = 640f * density,
            viewportWidthPx = viewportW, viewportHeightPx = viewportH,
            safeTopPx = safeTop, safeBottomPx = safeBottom, chatBottomPx = chatBottom,
            imeBottomPx = 760f * density, cardHeightPx = cardH, density = density,
        )
        assertEquals(extremeIme.minTopPx, extremeIme.topPx, 0.5f)

        // Asymmetric corner radii & Paper spine stripe mirror across left and right handles
        val glassLeft = resolveQuickNoteCardCornerSpec(leftSide = true, paper = false)
        val glassRight = resolveQuickNoteCardCornerSpec(leftSide = false, paper = false)
        assertEquals(10f, glassLeft.topStartDp, 0.01f)
        assertEquals(20f, glassLeft.topEndDp, 0.01f)
        assertEquals(20f, glassRight.topStartDp, 0.01f)
        assertEquals(10f, glassRight.topEndDp, 0.01f)
        assertEquals(0f, glassLeft.spineStripeWidthDp, 0.01f)

        val paperLeft = resolveQuickNoteCardCornerSpec(leftSide = true, paper = true)
        val paperRight = resolveQuickNoteCardCornerSpec(leftSide = false, paper = true)
        assertEquals(4f, paperLeft.topStartDp, 0.01f)
        assertEquals(10f, paperLeft.topEndDp, 0.01f)
        assertEquals(3f, paperLeft.spineStripeWidthDp, 0.01f)
        assertTrue(paperLeft.spineOnLeft)
        assertEquals(10f, paperRight.topStartDp, 0.01f)
        assertEquals(4f, paperRight.topEndDp, 0.01f)
        assertEquals(3f, paperRight.spineStripeWidthDp, 0.01f)
        assertFalse(paperRight.spineOnLeft)
    }

    @Test
    fun equalPeerFocusArbitrationNeverStealsHostComposerFocusOrKillsQuickNoteOnImeDismiss() {
        // P-1J8: Opening the quick note never auto-focuses or pops up IME regardless of host composer / IME state;
        // the keyboard only opens once the user explicitly taps the note input box.
        assertFalse(shouldAutoFocusQuickNoteOnOpen(hostComposerFocused = false, imeOpen = false))
        assertFalse(shouldAutoFocusQuickNoteOnOpen(hostComposerFocused = true, imeOpen = false))
        assertFalse(shouldAutoFocusQuickNoteOnOpen(hostComposerFocused = false, imeOpen = true))
        assertFalse(shouldAutoFocusQuickNoteOnOpen(hostComposerFocused = true, imeOpen = true))

        // Host IME-dismiss clearFocus guard protects active quick note focus
        assertTrue(shouldClearHostFocusOnImeDismiss(quickCaptureFocused = false))
        assertFalse(shouldClearHostFocusOnImeDismiss(quickCaptureFocused = true))

        // Verify ChatPortOrchestrator integration with ChatContinuity.quickCaptureFocused & composerFocused
        val continuity = ChatContinuity()
        val session = SessionProjection(
            id = "codex:iss229",
            agent = "codex",
            displayTitle = "Anchored Note",
            preview = "",
            status = "idle",
            updatedAt = "",
            accountRef = "",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "primary",
            modelId = "",
            timestampMs = 0L,
            writable = true,
            capabilities = setOf("send"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "agent-pocket",
            projectName = "AgentPocket",
            parentSessionId = "",
        )
        val sendControls = WorkbenchModels.SendControlMatrix(
            canQueue = true,
            queueReason = "",
            canSteer = false,
            canSelectSteer = false,
            steerDeclared = false,
            steerReason = "",
            canInterruptTurn = false,
            canEmergencyStop = false,
            canCancelQueued = false,
            expectedTurnId = "",
        )
        val projection = ChatProjection(
            sendingOperationId = null,
            activeDraft = WorkbenchModels.SessionDraft(sessionId = session.id),
            activeSession = session,
            appUpdate = AppUpdater.AppUpdateUiState(),
            chatLoadedNonce = 1L,
            chatOpenNonce = 1L,
            chatStatus = "idle",
            chatStatusExtra = "",
            connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
            currentTurnId = "",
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
            sending = false,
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
            useMapMode = false,
        )
        val resources = object : ChatResources {
            override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
            override fun camera(): String = ""
            override fun saveCamera(value: String) {}
            override fun thumbnail(url: String): android.graphics.Bitmap? = null
            override fun attachment(url: String): File = File("unused")
            override fun children(): List<PocketModels.SessionItem> = emptyList()
            override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView =
                throw UnsupportedOperationException("Not used in headless unit test")
        }
        val orchestrator = ChatPortOrchestrator(
            sessionId = session.id,
            resources = resources,
            continuity = continuity,
            initialState = projection,
            initialActions = ChatPortActions.fromDispatch { true },
        )

        orchestrator.setComposerFocused(true)
        assertTrue(continuity.composerFocused.value)
        orchestrator.setComposerFocused(false)
        assertFalse(continuity.composerFocused.value)

        // When quick capture holds focus, IME close must NOT trigger host clearFocus
        continuity.quickCaptureFocused.value = true
        assertFalse(orchestrator.onImeVisibilityChanged(true))
        assertFalse("Host orchestrator must not clear focus while quick capture owns focus", orchestrator.onImeVisibilityChanged(false))

        // When quick capture does NOT hold focus, host IME close clears focus normally
        continuity.quickCaptureFocused.value = false
        assertFalse(orchestrator.onImeVisibilityChanged(true))
        assertTrue(orchestrator.onImeVisibilityChanged(false))
    }

    @Test
    fun lifecycleStateMachineExpiringNudgeReduceMotionAndDraftBeadFollowSpec() {
        assertEquals(10_000L, resolveQuickNoteIdleTimeoutMs(hasDraft = false))
        assertEquals(15_000L, resolveQuickNoteIdleTimeoutMs(hasDraft = true))
        assertEquals(3_000L, QUICK_NOTE_EXPIRING_DURATION_MS)
        assertEquals(0.56f, QUICK_NOTE_EXPIRING_ALPHA, 0.001f)
        assertEquals(6f, QUICK_NOTE_EXPIRING_NUDGE_DP, 0.01f)
        assertEquals(2, QUICK_NOTE_EXPIRING_NUDGE_COUNT)
        assertEquals(180, QUICK_NOTE_DOCK_ANIMATION_MS)
        assertEquals(450L, QUICK_NOTE_SAVE_CONFIRM_MS)

        // Active pause conditions
        assertTrue(shouldPauseQuickNoteLifecycle(focused = true, choosingProject = false))
        assertTrue(shouldPauseQuickNoteLifecycle(focused = false, choosingProject = true))
        assertTrue(shouldPauseQuickNoteLifecycle(focused = false, choosingProject = false, confirmingSave = true))
        assertTrue(shouldPauseQuickNoteLifecycle(focused = false, choosingProject = false, dragging = true))
        assertFalse(shouldPauseQuickNoteLifecycle(focused = false, choosingProject = false))

        // Paused always stays Active regardless of elapsed time
        assertEquals(QuickNoteLifecyclePhase.Active, resolveQuickNoteLifecyclePhase(99_999L, hasDraft = false, paused = true))

        // Empty draft: 0..9999 -> Idle, 10000..12999 -> Expiring, >= 13000 -> Docked
        assertEquals(QuickNoteLifecyclePhase.Idle, resolveQuickNoteLifecyclePhase(0L, hasDraft = false, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Idle, resolveQuickNoteLifecyclePhase(9_999L, hasDraft = false, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Expiring, resolveQuickNoteLifecyclePhase(10_000L, hasDraft = false, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Expiring, resolveQuickNoteLifecyclePhase(12_999L, hasDraft = false, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Docked, resolveQuickNoteLifecyclePhase(13_000L, hasDraft = false, paused = false))

        // With draft: 0..14999 -> Idle, 15000..17999 -> Expiring, >= 18000 -> Docked
        assertEquals(QuickNoteLifecyclePhase.Idle, resolveQuickNoteLifecyclePhase(14_999L, hasDraft = true, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Expiring, resolveQuickNoteLifecyclePhase(15_000L, hasDraft = true, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Expiring, resolveQuickNoteLifecyclePhase(17_999L, hasDraft = true, paused = false))
        assertEquals(QuickNoteLifecyclePhase.Docked, resolveQuickNoteLifecyclePhase(18_000L, hasDraft = true, paused = false))

        // Expiring visual spec: alpha = 0.56f, 2x 6dp nudge; Reduce Motion keeps alpha 0.56f and zeroes displacement
        val expiringLeft = resolveQuickNotePhaseVisualSpec(QuickNoteLifecyclePhase.Expiring, leftSide = true, reduceMotion = false)
        assertEquals(0.56f, expiringLeft.targetAlpha, 0.001f)
        assertEquals(6f, expiringLeft.maxNudgeDp, 0.01f)
        assertEquals(2, expiringLeft.nudgeCount)
        assertEquals(-1f, expiringLeft.nudgeDirectionSign, 0.01f)

        val expiringReduced = resolveQuickNotePhaseVisualSpec(QuickNoteLifecyclePhase.Expiring, leftSide = false, reduceMotion = true)
        assertEquals(0.56f, expiringReduced.targetAlpha, 0.001f)
        assertEquals(0f, expiringReduced.maxNudgeDp, 0.01f)
        assertEquals(0, expiringReduced.nudgeCount)

        // Two distinct nudge peaks at progress 0.27 and 0.69 toward the attached edge, resting at 0 between/outside
        assertEquals(0f, resolveQuickNoteExpiringNudgeDp(0.05f, leftSide = true, reduceMotion = false), 0.01f)
        assertEquals(-6f, resolveQuickNoteExpiringNudgeDp(0.27f, leftSide = true, reduceMotion = false), 0.05f)
        assertEquals(0f, resolveQuickNoteExpiringNudgeDp(0.48f, leftSide = true, reduceMotion = false), 0.01f)
        assertEquals(-6f, resolveQuickNoteExpiringNudgeDp(0.69f, leftSide = true, reduceMotion = false), 0.05f)
        assertEquals(6f, resolveQuickNoteExpiringNudgeDp(0.27f, leftSide = false, reduceMotion = false), 0.05f)
        assertEquals(6f, resolveQuickNoteExpiringNudgeDp(0.69f, leftSide = false, reduceMotion = false), 0.05f)
        assertEquals(0f, resolveQuickNoteExpiringNudgeDp(0.27f, leftSide = true, reduceMotion = true), 0.001f)
        assertEquals(0f, resolveQuickNoteExpiringNudgeDp(0.69f, leftSide = false, reduceMotion = true), 0.001f)

        // Touch wake / Active restores full opacity
        assertEquals(1f, resolveQuickNotePhaseVisualSpec(QuickNoteLifecyclePhase.Active, leftSide = true, reduceMotion = false).targetAlpha, 0.001f)

        // Pending-draft bead on P14 handle: only visible when docked with non-blank draft
        assertTrue(shouldShowQuickNoteDraftBead(captureOpen = false, draftText = "半条灵感草稿"))
        assertFalse(shouldShowQuickNoteDraftBead(captureOpen = true, draftText = "半条灵感草稿"))
        assertFalse(shouldShowQuickNoteDraftBead(captureOpen = false, draftText = "   "))
        assertFalse(shouldShowQuickNoteDraftBead(captureOpen = false, draftText = ""))

        // Draft bead dual-skin visual specs (4.5dp; Glass has halo, Paper has null halo & vermilion seal)
        for (night in listOf(false, true)) {
            val glassBead = resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = "mint", paper = false)
            assertEquals(4.5f, glassBead.beadSizeDp, 0.01f)
            assertTrue("Glass draft bead must have soft radial halo", glassBead.haloColor != null && glassBead.haloRadiusDp > 0f)

            val paperBead = resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = "mint", paper = true)
            assertEquals(4.5f, paperBead.beadSizeDp, 0.01f)
            assertNull("Paper draft bead must not render glass halo", paperBead.haloColor)
            assertEquals(0f, paperBead.haloRadiusDp, 0.01f)
            assertEquals(JournalPaper.pine(night), paperBead.beadColor)
        }

        // Reduce motion durations stay shorter than normal motion
        assertTrue(resolveQuickCaptureEntranceDurationMs(reduceMotion = true) < resolveQuickCaptureEntranceDurationMs(reduceMotion = false))
        assertTrue(resolveQuickNoteDockDurationMs(reduceMotion = true) < resolveQuickNoteDockDurationMs(reduceMotion = false))
    }

    @Test
    fun edgeDirectedSwipeToDockRespectsHandleSideAnd48DpThreshold() {
        val density = 3f
        assertEquals(48f, QUICK_NOTE_SWIPE_DISMISS_THRESHOLD_DP, 0.01f)

        // Left handle: leftward drag follows finger and dismisses at >= 48dp; rightward drag is clamped to 0 and rejected
        assertEquals(-36f * density, resolveQuickNoteSwipeOffsetPx(leftSide = true, rawDragDxPx = -36f * density), 0.01f)
        assertEquals(0f, resolveQuickNoteSwipeOffsetPx(leftSide = true, rawDragDxPx = 40f * density), 0.01f)
        assertTrue(shouldDismissQuickNoteBySwipe(leftSide = true, totalDragDxPx = -48f * density, density = density))
        assertFalse(shouldDismissQuickNoteBySwipe(leftSide = true, totalDragDxPx = -47f * density, density = density))
        assertFalse(shouldDismissQuickNoteBySwipe(leftSide = true, totalDragDxPx = 72f * density, density = density))

        // Right handle: rightward drag follows finger and dismisses at >= 48dp; leftward drag is clamped to 0 and rejected
        assertEquals(36f * density, resolveQuickNoteSwipeOffsetPx(leftSide = false, rawDragDxPx = 36f * density), 0.01f)
        assertEquals(0f, resolveQuickNoteSwipeOffsetPx(leftSide = false, rawDragDxPx = -40f * density), 0.01f)
        assertTrue(shouldDismissQuickNoteBySwipe(leftSide = false, totalDragDxPx = 48f * density, density = density))
        assertFalse(shouldDismissQuickNoteBySwipe(leftSide = false, totalDragDxPx = 47f * density, density = density))
        assertFalse(shouldDismissQuickNoteBySwipe(leftSide = false, totalDragDxPx = -72f * density, density = density))

        // Brisk edge-directed flick (>= 500dp/s past half-threshold) also docks cleanly
        assertTrue(
            shouldDismissQuickNoteBySwipe(
                leftSide = true,
                totalDragDxPx = -26f * density,
                density = density,
                velocityXPxPerSec = -560f * density,
            ),
        )
        assertTrue(
            shouldDismissQuickNoteBySwipe(
                leftSide = false,
                totalDragDxPx = 26f * density,
                density = density,
                velocityXPxPerSec = 560f * density,
            ),
        )
    }

    @Test
    fun quickCaptureAndDismissPreserveHostChatDraftWhilePersistingOwnPerProjectDraft() {
        val store = linkedMapOf<String, String>()
        val prefs = IdeaPanelPreferences(
            read = { key, default -> store[key] ?: default },
            write = { key, value -> store[key] = value },
        )

        val initialHostDraft = "Default model quota is low; switch coding profile to standard tier"
        var hostDraft = TextFieldValue(initialHostDraft, TextRange(initialHostDraft.length))
        var hostDraftMutations = 0
        val capturedIdeas = mutableListOf<Pair<String, String>>()

        val scope = B0Scope(project = "agent-pocket", session = "session-1", mountGeneration = 1L)
        val bus = ScopedUiIntentBus(
            boundScope = scope,
            currentScope = { scope },
            canInsertDraft = { true },
            currentDraftText = { hostDraft.text },
            onInsertText = { text ->
                hostDraftMutations++
                hostDraft = insertIdea(hostDraft, text)
                true
            },
            onQuickCaptureIdea = { proj, title, _, _ ->
                capturedIdeas += proj to title
                true
            },
        )

        prefs.saveCaptureDraft("session-1", "agent-pocket", "把手等高非模态便签")
        prefs.saveCaptureDraft("session-1", "demo-project", "检查工具协议")
        assertEquals("把手等高非模态便签", prefs.captureDraft("session-1", "agent-pocket"))
        assertEquals("检查工具协议", prefs.captureDraft("session-1", "demo-project"))
        assertEquals(initialHostDraft, hostDraft.text)
        assertEquals(0, hostDraftMutations)

        val receipt = bus.submit(
            B0RequestId("iss229-capture-1"),
            B0Intent.QuickCaptureIdea(title = "把手等高非模态便签", notes = "", tags = "闪念"),
        )
        assertTrue(receipt is B0Receipt.Applied)
        assertEquals(listOf("agent-pocket" to "把手等高非模态便签"), capturedIdeas)
        assertEquals(initialHostDraft, hostDraft.text)
        assertEquals(0, hostDraftMutations)
    }

    @Test
    fun nonModalAnchoredArchitectureDualSkinAndZeroCouplingGuardsHold() {
        val captureSrc = readSource("feature/workbench/ideas/QuickIdeaCaptureCard.kt")
        val edgeSrc = readSource("feature/workbench/ideas/ProjectIdeasEdge.kt")
        val handleSrc = readSource("core/designsystem/sidebar/SidebarHandle.kt")
        val forbiddenToken = "LocalPaperJournal" + ".current"

        // 1. Strictly non-modal: zero Dialog, zero scrim, zero separate bottom notice pill, zero forced host clearFocus
        assertFalse("ISS-229 must not wrap quick note in a modal Dialog", captureSrc.contains("Dialog("))
        assertFalse("ISS-229 must not use DialogWindowProvider", captureSrc.contains("DialogWindowProvider"))
        assertFalse("ISS-229 must not render full-screen scrim", captureSrc.contains("scrimHeight"))
        assertFalse("ISS-229 must not mount separate bottom notice pill", captureSrc.contains("PaperCaptureNoticePill"))
        assertFalse("ISS-229 must not force-clear host composer focus on open", edgeSrc.contains("hostFocusManager.clearFocus(force = true)"))
        assertFalse("ISS-229 must not force-clear host focus inside QuickIdeaCaptureOverlay", captureSrc.contains("hostFocusManager.clearFocus(force = true)"))
        assertTrue("ISS-229 must preserve BackHandler for non-modal note dismiss", captureSrc.contains("BackHandler(enabled = visible"))
        assertTrue("ISS-229 must respect LocalReduceMotion.current", captureSrc.contains("LocalReduceMotion.current"))
        assertTrue("ISS-229 must wire in-place 450ms save confirmation", captureSrc.contains("QUICK_NOTE_SAVE_CONFIRM_MS"))
        assertTrue("P-1JK must expose externalDragging pause coupling on QuickIdeaCaptureOverlay", captureSrc.contains("externalDragging: Boolean = false"))
        assertTrue("P-1JK must pause quick-note lifecycle while external handle is dragging", captureSrc.contains("dragging = isSwiping || externalDragging"))
        assertFalse("P-1JK must keep handle mounted when captureOpen is true", edgeSrc.contains("showHandle && !captureOpen"))
        assertTrue("P-1JK must toggle sticky note on handle tap", edgeSrc.contains("if (captureOpen) captureOpen = false else openQuickCapture()"))
        assertTrue("P-1JK must pass live currentHandleCenterY into QuickIdeaCaptureOverlay", edgeSrc.contains("handleCenterYPx = currentHandleCenterY"))
        assertTrue("P-1JK must pass externalDragging into QuickIdeaCaptureOverlay", edgeSrc.contains("externalDragging = overlayState.verticalSliding"))
        assertTrue("ProjectIdeasEdge must wire pending-draft bead into EdgeArcHandle", edgeSrc.contains("hasPendingDraft = shouldShowQuickNoteDraftBead("))
        assertTrue("SidebarHandle must expose optional hasPendingDraft parameter", handleSrc.contains("hasPendingDraft: Boolean = false"))

        // 2. Zero skin-coupling leak across feature & sidebar files
        assertFalse("QuickIdeaCaptureCard must have zero $forbiddenToken references", captureSrc.contains(forbiddenToken))
        assertFalse("ProjectIdeasEdge must have zero $forbiddenToken references", edgeSrc.contains(forbiddenToken))
        assertFalse("SidebarHandle must have zero $forbiddenToken references", handleSrc.contains(forbiddenToken))
        assertFalse("QuickIdeaCaptureCard must not use surfaceVariant", captureSrc.contains("surfaceVariant"))

        // 3. Liquid Glass uses neutral FLOATING_GEM; Paper stays strictly 0 GlassProbe
        assertEquals(GlassMaterialTier.FLOATING_GEM, resolveEdgeArcGlassSpec(night = false, palette = "mint").tier)
        assertEquals(GlassMaterialTier.FLOATING_GEM, resolveEdgeArcGlassSpec(night = true, palette = "sky").tier)

        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val paperCaptureCard = captureSrc
            .substringAfter("private fun PaperQuickIdeaCaptureCard(")
            .substringBefore("private fun QuickIdeaCaptureCardBody(")
        val paperEdgeEar = handleSrc
            .substringAfter("private fun PaperEdgeHandleEar(")
            .substringBefore("internal fun SidebarHandle(")
        assertFalse("PaperQuickIdeaCaptureCard must stay glass-free", glassCall.containsMatchIn(paperCaptureCard))
        assertFalse("PaperEdgeHandleEar (including draft bead) must stay glass-free", glassCall.containsMatchIn(paperEdgeEar))

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val leftShape = RoundedCornerShape(topStart = 4.dp, topEnd = 10.dp, bottomStart = 4.dp, bottomEnd = 10.dp)
                val rightShape = RoundedCornerShape(topStart = 10.dp, topEnd = 4.dp, bottomStart = 10.dp, bottomEnd = 4.dp)
                Modifier.journalCard(night = night, cornerRadius = 10.dp, note = true, stackedShadow = true, customShape = leftShape)
                Modifier.journalCard(night = night, cornerRadius = 10.dp, note = true, stackedShadow = true, customShape = rightShape)
                resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = "cream", paper = true)
            }
            assertTrue("Paper anchored note & draft bead paths must emit zero GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun outsideTapDismissZoneExcludesTopBarNoteCardHandleAndBottomComposer() {
        val density = 3f
        val viewportW = 390f * density
        val viewportH = 844f * density
        val safeTop = 104f * density
        val chatBottom = 112f * density
        val handleY = 260f * density
        val cardLeft = 16f * density
        val cardTop = 188f * density
        val cardW = 319f * density
        val cardH = 144f * density

        fun check(xDp: Float, yDp: Float, leftSide: Boolean = true, imeDp: Float = 0f): Boolean =
            isQuickNoteOutsideTapDismissZone(
                tapX = xDp * density,
                tapY = yDp * density,
                safeTopPx = safeTop,
                viewportWidthPx = viewportW,
                viewportHeightPx = viewportH,
                chatBottomPx = chatBottom,
                imeBottomPx = imeDp * density,
                cardLeftPx = if (leftSide) cardLeft else viewportW - cardLeft - cardW,
                cardTopPx = cardTop,
                cardWidthPx = cardW,
                cardHeightPx = cardH,
                leftSide = leftSide,
                handleCenterYPx = handleY,
                density = density,
            )

        // 1. Inside top chrome -> must NOT dismiss
        assertFalse(check(xDp = 200f, yDp = 60f))
        // 2. Inside quick-capture sticky note -> must NOT dismiss
        assertFalse(check(xDp = 150f, yDp = 240f))
        // 3. Inside visible edge handle beside note -> must NOT dismiss
        assertFalse(check(xDp = 8f, yDp = 260f, leftSide = true))
        assertFalse(check(xDp = 382f, yDp = 260f, leftSide = false))
        // 4. Inside bottom chat composer (or soft keyboard when open) -> must NOT dismiss
        assertFalse(check(xDp = 200f, yDp = 780f))
        assertFalse(check(xDp = 200f, yDp = 600f, imeDp = 300f))

        // 5. Middle chat reading area below the note & opposite breathing lane -> MUST dismiss on tap
        assertTrue(check(xDp = 200f, yDp = 480f, leftSide = true))
        assertTrue(check(xDp = 360f, yDp = 240f, leftSide = true))
        assertTrue(check(xDp = 30f, yDp = 240f, leftSide = false))
    }
}
