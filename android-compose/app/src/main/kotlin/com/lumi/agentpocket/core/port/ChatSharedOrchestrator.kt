package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * Pure focus-preservation guard (ISS-229): host chat screens may clear composer focus on IME dismiss
 * only when the parallel non-modal quick-capture note does not currently hold focus.
 */
internal fun shouldClearHostFocusOnImeDismiss(quickCaptureFocused: Boolean): Boolean =
    !quickCaptureFocused

/**
 * Headless shared chat state orchestrator mounted by any chat skin via [rememberChatPortOrchestrator].
 *
 * Eliminates duplicated send-mode arbitration, edit/quote banner lifecycle, anti-duplicate submission,
 * chrome tuck locking/untucking, subagent live-progress ticking, and IME focus cleanup boilerplate.
 * Pure headless runtime layer with zero visual skin dependencies.
 */
@Stable
internal class ChatPortOrchestrator(
    val sessionId: String,
    override val resources: ChatResources,
    override val continuity: ChatContinuity,
    initialState: ChatProjection,
    initialActions: ChatPortActions,
    initialPureReadingMode: Boolean = false,
    private val onPureReadingModePersist: (Boolean) -> Unit = {},
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) : ChatPort {

    private var currentState: ChatProjection by mutableStateOf(initialState)
    private var currentActions: ChatPortActions by mutableStateOf(initialActions)
    private var currentImeVisible: Boolean by mutableStateOf(false)
    private var sawImeVisible: Boolean = false
    private var submitGuardInFlight: Boolean = false

    override val actions: ChatPortActions
        get() = currentActions

    var sendMode: WorkbenchModels.SendActionKind by mutableStateOf(
        ChatSendModeArbitration.resolveEffectiveSendMode(
            preferred = resources.initialMode(initialState.sendControls.canSelectSteer),
            matrix = initialState.sendControls,
            online = initialState.connMeta.online,
            isSecondarySession = initialState.activeSession?.isSecondarySession() == true,
            userPicked = continuity.userPickedSendMode.value,
            initialWhenSteerAvailable = resources.initialMode(true)
        )
    )
        private set

    private var pureReadingModeState: Boolean by mutableStateOf(initialPureReadingMode)
    val pureReadingMode: Boolean
        get() = pureReadingModeState

    var chromeState: ImmersiveChromeState by mutableStateOf(ImmersiveChromeState())
        private set

    private var composerFocusedState: Boolean by mutableStateOf(false)
    val composerFocused: Boolean
        get() = composerFocusedState

    var subagentNowMs: Long by mutableLongStateOf(nowMsProvider())
        private set

    var jumpTargetMessageId: String? by mutableStateOf(null)
        private set

    var jumpNonce: Long by mutableLongStateOf(0L)
        private set

    var showSessionInfoSheet: Boolean by mutableStateOf(false)
    var showAiStudioControlSheet: Boolean by mutableStateOf(false)
    var showCodexPermissionsSheet: Boolean by mutableStateOf(false)
    var showAntigravityPermissionsSheet: Boolean by mutableStateOf(false)
    var showXmlTagRulesSheet: Boolean by mutableStateOf(false)
    var editingAiStudioTurn: Pair<Int, PocketModels.TurnNode>? by mutableStateOf(null)
    var pendingDeleteAiStudioTurn: Pair<Int, PocketModels.TurnNode>? by mutableStateOf(null)
    var submittingAiStudioAction: Boolean by mutableStateOf(false)

    val activeBanner: ChatEditBannerState
        get() = ChatEditBannerCoordinator.activeForSession(
            banner = ChatEditBannerCoordinator.fromComposerBanner(continuity.composerBanner.value),
            currentSessionId = sessionId
        )

    val activeComposerBanner: ComposerBanner?
        get() = ChatEditBannerCoordinator.toComposerBanner(activeBanner)

    private val canInPlaceEditNow: Boolean
        get() = SessionCapabilities.supportsEditAndResend(currentState.activeSession?.capabilities.orEmpty())

    val bottomTuckLocked: Boolean
        get() = ChatChromeTuckPolicy.resolveBottomChromeTuckLock(
            imeVisible = currentImeVisible,
            composerFocused = composerFocused,
            hasActiveEditBanner = activeBanner.isActive
        )

    override val snapshot: ChatPortSnapshot
        get() {
            val session = requireNotNull(currentState.activeSession) {
                "ChatPortOrchestrator requires an activeSession for sessionId=$sessionId"
            }
            return ChatPortSnapshot.project(
                state = currentState,
                session = session,
                inputText = continuity.editorValue(currentState.activeDraft).text,
                effectiveSendMode = sendMode,
                userPickedSendMode = continuity.userPickedSendMode.value,
                editBanner = activeBanner,
                pureReadingMode = pureReadingMode,
                chromeState = chromeState,
                composerFocused = composerFocused,
                imeVisible = currentImeVisible,
                showHeaderMenu = continuity.showHeaderMenu.value,
                subagentNowMs = subagentNowMs
            )
        }

    internal fun syncHostInputs(
        state: ChatProjection,
        actions: ChatPortActions,
        imeVisible: Boolean
    ) {
        currentState = state
        currentActions = actions
        currentImeVisible = imeVisible
        if (!state.sending) {
            submitGuardInFlight = false
        }
    }

    fun reconcileSendMode() {
        val state = currentState
        val isSecondary = state.activeSession?.isSecondarySession() == true
        sendMode = ChatSendModeArbitration.resolveEffectiveSendMode(
            preferred = sendMode,
            matrix = state.sendControls,
            online = state.connMeta.online,
            isSecondarySession = isSecondary,
            userPicked = continuity.userPickedSendMode.value,
            initialWhenSteerAvailable = resources.initialMode(true)
        )
    }

    fun reconcileChrome() {
        val state = currentState
        if (state.useMapMode && pureReadingMode) {
            setPureReadingMode(false)
        }
        val next = ChatChromeTuckPolicy.reconcileChromeState(
            current = chromeState,
            pureReadingMode = pureReadingMode,
            useMapMode = state.useMapMode,
            bottomTuckLocked = bottomTuckLocked
        )
        if (next != chromeState) {
            chromeState = next
        }
    }

    /**
     * Tracks IME visibility transitions and reports `true` exactly when the soft keyboard
     * closes after having been visible, allowing the host screen to clear input focus cleanly
     * without interrupting an actively focused non-modal quick-capture note (ISS-229).
     */
    fun onImeVisibilityChanged(imeVisible: Boolean): Boolean {
        currentImeVisible = imeVisible
        val shouldClearFocus = if (imeVisible) {
            sawImeVisible = true
            false
        } else if (sawImeVisible) {
            sawImeVisible = false
            shouldClearHostFocusOnImeDismiss(quickCaptureFocused = continuity.quickCaptureFocused.value)
        } else {
            false
        }
        reconcileChrome()
        return shouldClearFocus
    }

    fun tickSubagentClock(nowMs: Long = nowMsProvider()) {
        subagentNowMs = nowMs
    }

    fun selectSendMode(kind: WorkbenchModels.SendActionKind): Boolean {
        if (!currentActions.composer.selectSendMode(kind)) return false
        sendMode = kind
        continuity.userPickedSendMode.value = true
        currentActions.composer.clearSteerConflict()
        return true
    }

    fun startReEdit(
        node: PocketModels.TurnNode,
        preferInPlace: Boolean = canInPlaceEditNow
    ): ChatReEditTransition {
        val existingDraft = if (currentState.activeDraft.sessionId == sessionId) {
            continuity.editorValue(currentState.activeDraft).text
        } else {
            ""
        }
        val transition = ChatEditBannerCoordinator.startReEdit(
            sessionId = sessionId,
            node = node,
            canInPlaceEdit = canInPlaceEditNow,
            preferInPlace = preferInPlace,
            existingDraft = existingDraft
        )
        if (transition.shouldUntuckBottom && chromeState.isBottomTucked) {
            chromeState = chromeState.untuckBottom()
        }
        when (transition) {
            is ChatReEditTransition.PollReceipt -> {
                currentActions.queue.pollReceipt(transition.operationId)
            }
            is ChatReEditTransition.EnterBanner -> {
                currentActions.composer.updateDraft(transition.draftText)
                continuity.composerBanner.value = ChatEditBannerCoordinator.toComposerBanner(transition.banner)
            }
        }
        return transition
    }

    fun startQuote(node: PocketModels.TurnNode): ChatQuoteTransition {
        val transition = ChatEditBannerCoordinator.startQuote(sessionId = sessionId, node = node)
        if (transition.shouldUntuckBottom && chromeState.isBottomTucked) {
            chromeState = chromeState.untuckBottom()
        }
        continuity.composerBanner.value = ChatEditBannerCoordinator.toComposerBanner(transition.banner)
        return transition
    }

    fun toggleReEditInPlace(): ChatEditBannerState {
        val next = ChatEditBannerCoordinator.toggleInPlaceEdit(
            current = activeBanner,
            canInPlaceEdit = canInPlaceEditNow
        )
        continuity.composerBanner.value = ChatEditBannerCoordinator.toComposerBanner(next)
        return next
    }

    fun cancelEditBanner(): ChatEditBannerState {
        val next = ChatEditBannerCoordinator.cancelEditBanner(activeBanner)
        continuity.composerBanner.value = null
        return next
    }

    fun submitDraft(
        rawText: String,
        actionKind: WorkbenchModels.SendActionKind = sendMode
    ): Boolean {
        val inFlight = submitGuardInFlight || currentState.sending
        return when (
            val payload = ChatEditBannerCoordinator.resolveSubmitPayload(
                banner = activeBanner,
                currentSessionId = sessionId,
                rawText = rawText,
                actionKind = actionKind,
                inFlight = inFlight
            )
        ) {
            is ChatSubmitPayload.Reject -> {
                currentActions.shell.toast(payload.toast)
                false
            }
            is ChatSubmitPayload.InPlaceEdit -> {
                submitGuardInFlight = true
                val sent = try {
                    currentActions.composer.editTurnAndResend(payload.turnId, payload.text)
                } finally {
                    if (!currentState.sending) submitGuardInFlight = false
                }
                if (sent) {
                    if (payload.clearDraftOnSuccess) {
                        currentActions.composer.updateDraft("")
                    }
                    if (payload.clearBannerOnSuccess) {
                        continuity.composerBanner.value = null
                    }
                }
                sent
            }
            is ChatSubmitPayload.SendMessage -> {
                submitGuardInFlight = true
                val sent = try {
                    currentActions.composer.send(payload.text, payload.wireMode)
                } finally {
                    if (!currentState.sending) submitGuardInFlight = false
                }
                if (sent && payload.clearBannerOnSuccess) {
                    continuity.composerBanner.value = null
                }
                sent
            }
        }
    }

    fun setPureReadingMode(enabled: Boolean) {
        if (pureReadingModeState == enabled) return
        pureReadingModeState = enabled
        onPureReadingModePersist(enabled)
        if (enabled && chromeState.isAnyTucked) {
            chromeState = chromeState.untuckAll()
        }
    }

    fun setComposerFocused(focused: Boolean) {
        if (composerFocusedState == focused && continuity.composerFocused.value == focused) return
        composerFocusedState = focused
        continuity.composerFocused.value = focused
        reconcileChrome()
    }

    fun onTopChromeSideChange(nextSide: ChromeTuckSide) {
        chromeState = chromeState.withTop(nextSide)
    }

    fun onBottomChromeSideChange(nextSide: ChromeTuckSide) {
        chromeState = chromeState.withBottom(nextSide, bottomLocked = bottomTuckLocked)
    }

    fun untuckTop() {
        chromeState = chromeState.untuckTop()
    }

    fun untuckBottom() {
        chromeState = chromeState.untuckBottom()
    }

    fun untuckAll() {
        chromeState = chromeState.untuckAll()
    }

    fun requestJumpToMessage(messageId: String?) {
        jumpTargetMessageId = messageId
        jumpNonce++
    }

    fun openSubagentDashboard(): ChatSubagentDashboardTarget {
        val subagents = currentState.activeSession?.subagentCounts(currentState.runProgress)
            ?: SubagentCounts(active = 0, total = 0)
        val target = resolveSubagentDashboardTarget(subagents, currentState)
        when (target) {
            ChatSubagentDashboardTarget.SUBAGENTS_SHEET -> {
                continuity.showSubagentsSheet.value = true
            }
            ChatSubagentDashboardTarget.RUN_PROGRESS_SHEET -> {
                continuity.showRunProgressSheet.value = true
            }
            ChatSubagentDashboardTarget.MODEL_SETTINGS_SHEET -> {
                currentActions.queue.refreshStatus()
                continuity.showModelSettingsSheet.value = true
            }
        }
        return target
    }
}

/**
 * Mounts a session-scoped [ChatPortOrchestrator] and wires all shared side effects
 * (send-mode arbitration, subagent live-progress clock, chrome auto-untuck, IME focus reset).
 */
@Composable
internal fun rememberChatPortOrchestrator(
    state: ChatProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    actions: ChatPortActions,
    imeVisible: Boolean,
    onImeDismissed: () -> Unit = {}
): ChatPortOrchestrator? {
    val session = state.activeSession ?: return null
    var savedPureReading by rememberSaveable(session.id) { mutableStateOf(false) }
    val currentOnImeDismissed by rememberUpdatedState(onImeDismissed)

    val orchestrator = remember(session.id, resources, continuity) {
        ChatPortOrchestrator(
            sessionId = session.id,
            resources = resources,
            continuity = continuity,
            initialState = state,
            initialActions = actions,
            initialPureReadingMode = savedPureReading,
            onPureReadingModePersist = { savedPureReading = it }
        )
    }
    orchestrator.syncHostInputs(state = state, actions = actions, imeVisible = imeVisible)

    val isSecondarySession = session.isSecondarySession()
    val sessionRunning = isChatSessionRunning(state.chatStatus, session.status, state.runProgress)

    LaunchedEffect(
        session.id,
        isSecondarySession,
        sessionRunning,
        state.mapData.turns.isEmpty()
    ) {
        if (!isSecondarySession || !sessionRunning || state.mapData.turns.isNotEmpty()) {
            return@LaunchedEffect
        }
        while (true) {
            orchestrator.tickSubagentClock()
            delay(1000L)
        }
    }

    LaunchedEffect(
        session.id,
        state.sendControls.canSelectSteer,
        state.sendControls.canSteer,
        state.sendControls.expectedTurnId,
        state.sendControls.immediateStartsNewTurn,
        state.connMeta.online,
        isSecondarySession
    ) {
        orchestrator.reconcileSendMode()
    }

    LaunchedEffect(session.id, state.useMapMode, orchestrator.pureReadingMode, orchestrator.bottomTuckLocked) {
        orchestrator.reconcileChrome()
    }

    LaunchedEffect(session.id, imeVisible) {
        if (orchestrator.onImeVisibilityChanged(imeVisible)) {
            currentOnImeDismissed()
        }
    }

    return orchestrator
}
