package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.lumi.agentpocket.R
import java.util.Locale

/**
 * Layer 1 Headless Chat Port contract (ISS-183 / B0 aligned).
 *
 * Pure business-state arbitration, edit/quote banner coordination, chrome-tuck policy,
 * immutable read-only view snapshot, and strongly typed action ports shared across chat skins.
 * Zero visual skin coupling.
 */
@Immutable
internal data class ChatSendModeResolution(
    val effectiveMode: WorkbenchModels.SendActionKind,
    val preservedOfflineDraftChoice: Boolean = false,
    val fellBackToQueue: Boolean = false,
    val blockedBySecondaryWithoutTurnId: Boolean = false
)

internal object ChatSendModeArbitration {

    /**
     * Running or live-progress secondary (subagent) sessions without an independent steerable turnId
     * cannot execute an immediate steer unless the backend explicitly declares new-turn immediate start.
     */
    fun isSecondaryWithoutSteerableTurn(
        matrix: WorkbenchModels.SendControlMatrix,
        isSecondarySession: Boolean
    ): Boolean = isSecondarySession &&
        !matrix.canSteer &&
        !matrix.immediateStartsNewTurn &&
        matrix.expectedTurnId.isBlank()

    fun resolve(
        preferred: WorkbenchModels.SendActionKind,
        matrix: WorkbenchModels.SendControlMatrix,
        online: Boolean,
        isSecondarySession: Boolean = false,
        userPicked: Boolean = true,
        initialWhenSteerAvailable: WorkbenchModels.SendActionKind = preferred
    ): ChatSendModeResolution {
        val secondaryBlocked = online && isSecondaryWithoutSteerableTurn(matrix, isSecondarySession)
        val steerSelectableNow = online && matrix.canSelectSteer && !secondaryBlocked

        if (!online) {
            if (preferred == WorkbenchModels.SendActionKind.STEER) {
                return if (userPicked) {
                    ChatSendModeResolution(
                        effectiveMode = WorkbenchModels.SendActionKind.STEER,
                        preservedOfflineDraftChoice = true
                    )
                } else {
                    ChatSendModeResolution(
                        effectiveMode = WorkbenchModels.SendActionKind.QUEUE,
                        fellBackToQueue = true
                    )
                }
            }
            return ChatSendModeResolution(effectiveMode = WorkbenchModels.SendActionKind.QUEUE)
        }

        if (preferred == WorkbenchModels.SendActionKind.STEER) {
            return if (steerSelectableNow) {
                ChatSendModeResolution(effectiveMode = WorkbenchModels.SendActionKind.STEER)
            } else {
                ChatSendModeResolution(
                    effectiveMode = WorkbenchModels.SendActionKind.QUEUE,
                    fellBackToQueue = true,
                    blockedBySecondaryWithoutTurnId = secondaryBlocked
                )
            }
        }

        if (!userPicked && steerSelectableNow && initialWhenSteerAvailable == WorkbenchModels.SendActionKind.STEER) {
            return ChatSendModeResolution(effectiveMode = WorkbenchModels.SendActionKind.STEER)
        }

        return ChatSendModeResolution(effectiveMode = WorkbenchModels.SendActionKind.QUEUE)
    }

    /**
     * Resolves the effective send mode unifying offline draft-choice preservation,
     * `canSelectSteer` arbitration, secondary-session missing-turnId fallback, and queue fallback.
     */
    fun resolveEffectiveSendMode(
        preferred: WorkbenchModels.SendActionKind,
        matrix: WorkbenchModels.SendControlMatrix,
        online: Boolean,
        isSecondarySession: Boolean = false,
        userPicked: Boolean = true,
        initialWhenSteerAvailable: WorkbenchModels.SendActionKind = preferred
    ): WorkbenchModels.SendActionKind = resolve(
        preferred = preferred,
        matrix = matrix,
        online = online,
        isSecondarySession = isSecondarySession,
        userPicked = userPicked,
        initialWhenSteerAvailable = initialWhenSteerAvailable
    ).effectiveMode
}

@Immutable
internal sealed interface ChatEditBannerState {
    val sessionId: String?
        get() = null

    val isActive: Boolean
        get() = this !is None

    data object None : ChatEditBannerState

    @Immutable
    data class ReEdit(
        override val sessionId: String,
        val turnId: String,
        val originalText: String,
        val turnStatus: String,
        val inPlace: Boolean,
        val turn: PocketModels.TurnNode? = null
    ) : ChatEditBannerState {
        val alreadySent: Boolean
            get() = turnStatus !in NOT_SENT_STATUSES
    }

    @Immutable
    data class Quote(
        override val sessionId: String,
        val turnId: String,
        val originalText: String,
        val previewText: String,
        val turn: PocketModels.TurnNode? = null
    ) : ChatEditBannerState

    companion object {
        internal val NOT_SENT_STATUSES: Set<String> = setOf("rejected", "cancelled")
    }
}

@Immutable
internal sealed interface ChatReEditTransition {
    val shouldUntuckBottom: Boolean

    @Immutable
    data class PollReceipt(
        val operationId: String,
        override val shouldUntuckBottom: Boolean = true
    ) : ChatReEditTransition

    @Immutable
    data class EnterBanner(
        val banner: ChatEditBannerState.ReEdit,
        val draftText: String,
        override val shouldUntuckBottom: Boolean = true
    ) : ChatReEditTransition
}

@Immutable
internal data class ChatQuoteTransition(
    val banner: ChatEditBannerState.Quote,
    val shouldUntuckBottom: Boolean = true
)

internal enum class ChatSubmitRejectReason(@StringRes val toastRes: Int) {
    IN_FLIGHT(R.string.chat_toast_in_flight),
    UNCHANGED_ALREADY_SENT(R.string.chat_toast_unchanged_already_sent),
    EMPTY_INPLACE_EDIT(R.string.chat_toast_empty_inplace_edit)
}

@Immutable
internal sealed interface ChatSubmitPayload {
    @Immutable
    data class Reject(
        val reason: ChatSubmitRejectReason,
        val toast: String
    ) : ChatSubmitPayload

    @Immutable
    data class InPlaceEdit(
        val turnId: String,
        val text: String,
        val clearDraftOnSuccess: Boolean = true,
        val clearBannerOnSuccess: Boolean = true
    ) : ChatSubmitPayload

    @Immutable
    data class SendMessage(
        val text: String,
        val wireMode: String,
        val actionKind: WorkbenchModels.SendActionKind,
        val clearBannerOnSuccess: Boolean = true
    ) : ChatSubmitPayload
}

internal object ChatEditBannerCoordinator {
    const val QUOTE_PREVIEW_MAX_CHARS: Int = 60
    const val TOAST_IN_FLIGHT: String = "正在发送中，请稍候"
    const val TOAST_UNCHANGED_ALREADY_SENT: String = "这条已发送，修改后再发"
    const val TOAST_EMPTY_INPLACE_EDIT: String = "请输入修改后的内容"

    fun activeForSession(
        banner: ChatEditBannerState,
        currentSessionId: String
    ): ChatEditBannerState = when (banner) {
        ChatEditBannerState.None -> ChatEditBannerState.None
        is ChatEditBannerState.ReEdit -> if (banner.sessionId == currentSessionId) banner else ChatEditBannerState.None
        is ChatEditBannerState.Quote -> if (banner.sessionId == currentSessionId) banner else ChatEditBannerState.None
    }

    fun startReEdit(
        sessionId: String,
        node: PocketModels.TurnNode,
        canInPlaceEdit: Boolean,
        preferInPlace: Boolean = canInPlaceEdit,
        existingDraft: String = ""
    ): ChatReEditTransition {
        val opId = node.operationId.orEmpty()
        val status = node.status.orEmpty()
        if (opId.isNotEmpty() && WorkbenchModels.isPendingSend(status)) {
            return ChatReEditTransition.PollReceipt(operationId = opId, shouldUntuckBottom = true)
        }
        val turnId = node.id.orEmpty()
        val fullText = node.fullText.orEmpty()
        val notSent = status in ChatEditBannerState.NOT_SENT_STATUSES
        val inPlace = !notSent && preferInPlace && canInPlaceEdit && turnId.isNotBlank()
        val draftText = if (inPlace || existingDraft.isBlank()) {
            fullText
        } else {
            SessionSendController.mergeRecalledText(existingDraft = existingDraft, recalled = fullText)
        }
        return ChatReEditTransition.EnterBanner(
            banner = ChatEditBannerState.ReEdit(
                sessionId = sessionId,
                turnId = turnId,
                originalText = fullText,
                turnStatus = status,
                inPlace = inPlace,
                turn = node
            ),
            draftText = draftText,
            shouldUntuckBottom = true
        )
    }

    fun startQuote(
        sessionId: String,
        node: PocketModels.TurnNode
    ): ChatQuoteTransition {
        val qaRecord = parseQuestionAnswerRecord(node)
        val fullText = if (qaRecord != null) {
            formatQuestionAnswerCopyText(qaRecord, node.fullText.orEmpty())
        } else {
            node.fullText.orEmpty()
        }
        val preview = formatQuotePreview(fullText)
        return ChatQuoteTransition(
            banner = ChatEditBannerState.Quote(
                sessionId = sessionId,
                turnId = node.id.orEmpty(),
                originalText = fullText,
                previewText = preview,
                turn = node
            ),
            shouldUntuckBottom = true
        )
    }

    fun toggleInPlaceEdit(
        current: ChatEditBannerState,
        canInPlaceEdit: Boolean
    ): ChatEditBannerState {
        if (current !is ChatEditBannerState.ReEdit) return current
        if (current.inPlace) {
            return current.copy(inPlace = false)
        }
        val canEnable = canInPlaceEdit && current.alreadySent && current.turnId.isNotBlank()
        return if (canEnable) current.copy(inPlace = true) else current
    }

    fun cancelEditBanner(current: ChatEditBannerState): ChatEditBannerState =
        if (current is ChatEditBannerState.None) current else ChatEditBannerState.None

    fun resolveSubmitPayload(
        banner: ChatEditBannerState,
        currentSessionId: String,
        rawText: String,
        actionKind: WorkbenchModels.SendActionKind,
        inFlight: Boolean = false
    ): ChatSubmitPayload {
        if (inFlight) {
            return ChatSubmitPayload.Reject(
                reason = ChatSubmitRejectReason.IN_FLIGHT,
                toast = TOAST_IN_FLIGHT
            )
        }
        val active = activeForSession(banner, currentSessionId)
        val trimmed = rawText.trim()
        return when (active) {
            ChatEditBannerState.None -> ChatSubmitPayload.SendMessage(
                text = rawText,
                wireMode = actionKind.wireMode,
                actionKind = actionKind,
                clearBannerOnSuccess = false
            )
            is ChatEditBannerState.ReEdit -> {
                if (active.inPlace) {
                    if (trimmed.isEmpty()) {
                        ChatSubmitPayload.Reject(
                            reason = ChatSubmitRejectReason.EMPTY_INPLACE_EDIT,
                            toast = TOAST_EMPTY_INPLACE_EDIT
                        )
                    } else {
                        ChatSubmitPayload.InPlaceEdit(
                            turnId = active.turnId,
                            text = trimmed,
                            clearDraftOnSuccess = true,
                            clearBannerOnSuccess = true
                        )
                    }
                } else {
                    val ready = WorkbenchModels.canSubmitEditedTurn(
                        original = active.originalText,
                        edited = trimmed,
                        alreadySent = active.alreadySent
                    )
                    if (!ready) {
                        ChatSubmitPayload.Reject(
                            reason = ChatSubmitRejectReason.UNCHANGED_ALREADY_SENT,
                            toast = TOAST_UNCHANGED_ALREADY_SENT
                        )
                    } else {
                        ChatSubmitPayload.SendMessage(
                            text = rawText,
                            wireMode = actionKind.wireMode,
                            actionKind = actionKind,
                            clearBannerOnSuccess = true
                        )
                    }
                }
            }
            is ChatEditBannerState.Quote -> {
                val quoted = active.previewText.ifBlank { formatQuotePreview(active.originalText) }
                val finalText = if (trimmed.isEmpty()) "" else "> 引用：$quoted\n\n$trimmed"
                ChatSubmitPayload.SendMessage(
                    text = finalText,
                    wireMode = actionKind.wireMode,
                    actionKind = actionKind,
                    clearBannerOnSuccess = true
                )
            }
        }
    }

    fun formatQuotePreview(fullText: String): String =
        PocketModels.truncate(fullText.replace('\n', ' '), QUOTE_PREVIEW_MAX_CHARS)

    fun fromComposerBanner(banner: ComposerBanner?): ChatEditBannerState {
        if (banner == null) return ChatEditBannerState.None
        val node = banner.turn
        val fullText = node.fullText.orEmpty()
        return when (banner.kind) {
            ComposerBannerKind.RE_EDIT -> ChatEditBannerState.ReEdit(
                sessionId = banner.sessionId,
                turnId = node.id.orEmpty(),
                originalText = fullText,
                turnStatus = node.status.orEmpty(),
                inPlace = false,
                turn = node
            )
            ComposerBannerKind.INPLACE_EDIT -> ChatEditBannerState.ReEdit(
                sessionId = banner.sessionId,
                turnId = node.id.orEmpty(),
                originalText = fullText,
                turnStatus = node.status.orEmpty(),
                inPlace = true,
                turn = node
            )
            ComposerBannerKind.QUOTE -> ChatEditBannerState.Quote(
                sessionId = banner.sessionId,
                turnId = node.id.orEmpty(),
                originalText = fullText,
                previewText = formatQuotePreview(fullText),
                turn = node
            )
        }
    }

    fun toComposerBanner(state: ChatEditBannerState): ComposerBanner? = when (state) {
        ChatEditBannerState.None -> null
        is ChatEditBannerState.ReEdit -> {
            val node = state.turn ?: PocketModels.TurnNode().apply {
                id = state.turnId
                fullText = state.originalText
                status = state.turnStatus
            }
            ComposerBanner(
                sessionId = state.sessionId,
                kind = if (state.inPlace) ComposerBannerKind.INPLACE_EDIT else ComposerBannerKind.RE_EDIT,
                turn = node
            )
        }
        is ChatEditBannerState.Quote -> {
            val node = state.turn ?: PocketModels.TurnNode().apply {
                id = state.turnId
                fullText = state.originalText
            }
            ComposerBanner(
                sessionId = state.sessionId,
                kind = ComposerBannerKind.QUOTE,
                turn = node
            )
        }
    }
}

internal object ChatChromeTuckPolicy {

    /**
     * Disables bottom chrome horizontal tuck whenever the soft keyboard is visible,
     * the composer input has focus, or a re-edit/quote banner is active.
     */
    fun resolveBottomChromeTuckLock(
        imeVisible: Boolean,
        composerFocused: Boolean,
        hasActiveEditBanner: Boolean
    ): Boolean = imeVisible || composerFocused || hasActiveEditBanner

    fun shouldAutoUntuckBottom(
        chromeState: ImmersiveChromeState,
        bottomTuckLocked: Boolean
    ): Boolean = bottomTuckLocked && chromeState.isBottomTucked

    fun shouldAutoUntuckBottom(
        isBottomTucked: Boolean,
        imeVisible: Boolean,
        composerFocused: Boolean,
        hasActiveEditBanner: Boolean
    ): Boolean = isBottomTucked && resolveBottomChromeTuckLock(
        imeVisible = imeVisible,
        composerFocused = composerFocused,
        hasActiveEditBanner = hasActiveEditBanner
    )

    fun shouldAutoUntuckAll(
        chromeState: ImmersiveChromeState,
        pureReadingMode: Boolean,
        useMapMode: Boolean
    ): Boolean = chromeState.isAnyTucked && (pureReadingMode || useMapMode)

    fun reconcileChromeState(
        current: ImmersiveChromeState,
        pureReadingMode: Boolean,
        useMapMode: Boolean,
        bottomTuckLocked: Boolean
    ): ImmersiveChromeState = when {
        shouldAutoUntuckAll(current, pureReadingMode, useMapMode) -> current.untuckAll()
        shouldAutoUntuckBottom(current, bottomTuckLocked) -> current.untuckBottom()
        else -> current
    }

    fun resolveTopChromeTuckEnabled(
        pureReadingMode: Boolean,
        useMapMode: Boolean,
        showHeaderMenu: Boolean
    ): Boolean = !pureReadingMode && !useMapMode && !showHeaderMenu

    fun resolveBottomChromeTuckEnabled(
        pureReadingMode: Boolean,
        useMapMode: Boolean,
        bottomTuckLocked: Boolean
    ): Boolean = !pureReadingMode && !useMapMode && !bottomTuckLocked
}

internal enum class ChatSubagentDashboardTarget {
    SUBAGENTS_SHEET,
    RUN_PROGRESS_SHEET,
    MODEL_SETTINGS_SHEET
}

internal fun resolveSubagentDashboardTarget(
    subagents: SubagentCounts,
    state: ChatProjection
): ChatSubagentDashboardTarget = when {
    subagents.total > 0 -> ChatSubagentDashboardTarget.SUBAGENTS_SHEET
    state.runProgress != null ||
        state.lastCompletedRunProgress != null ||
        state.liveTools.isNotEmpty() ||
        state.planSteps.isNotEmpty() -> ChatSubagentDashboardTarget.RUN_PROGRESS_SHEET
    else -> ChatSubagentDashboardTarget.MODEL_SETTINGS_SHEET
}

@Stable
internal interface ChatShellChromeActions {
    fun back()
    fun toggleNight()
    fun cyclePalette()
    fun cycleStreamPace()
    fun toggleMapMode()
    fun toggleLandscape()
    fun openTelemetry()
    fun openSettings()
    fun openAppUpdate()
    fun sessionMenu(open: Boolean)
    fun toast(message: String)
}

@Stable
internal interface ChatComposerActions {
    fun pickAttachment(imageOnly: Boolean)
    fun retryAttachment(localId: String)
    fun removeAttachment(localId: String)
    fun selectSendMode(kind: WorkbenchModels.SendActionKind): Boolean
    fun draftEditor(open: Boolean)
    fun send(text: String, wireMode: String): Boolean
    fun updateDraft(text: String)
    fun clearSteerConflict()
    fun editTurnAndResend(turnId: String, text: String): Boolean
}

@Stable
internal interface ChatQueueControlActions {
    fun stop()
    fun refreshSession()
    fun refreshStatus()
    fun loadOlder()
    fun cancelQueuedOp(opId: String)
    fun promoteQueued(item: QueuedOperationItem)
    fun cancelQueuedOnly(item: QueuedOperationItem)
    fun pauseAndEditLastInput(queuedOpId: String?, fallbackText: String, onRestored: (String) -> Unit)
    fun skipPendingOp(opId: String)
    fun pollReceipt(opId: String)
}

@Stable
internal interface ChatInspectActions {
    fun rename(title: String)
    fun fetchOutline()
    fun jumpToUnloadedAnchor(anchorId: String, onComplete: (Boolean) -> Unit)
    fun fetchModelSettings()
    fun saveModelSettings(model: String, effort: String, onComplete: (Boolean) -> Unit)
    fun fetchAiStudioConfig()
    fun patchAiStudioConfig(before: AiStudioConfigState, after: AiStudioConfigState, onDone: (Boolean) -> Unit)
    fun performAiStudioTurnAction(action: AiStudioTurnAction, turnIndex: Int, text: String?, onDone: (Boolean) -> Unit)
    fun saveXmlTagRules(rules: List<XmlTagRule>)
    fun resetXmlTagRules()
    fun fetchSessionTelemetry(scope: String, force: Boolean)
    fun loadMoreTelemetrySteps()
    fun selectFixtureScenario(scenario: WorkbenchModels.FixtureScenario)
    fun openProcess(turnId: String)
    fun openSubagentSession(session: PocketModels.SessionItem)
}

/**
 * Strongly typed chat action port consolidating the 45 flat positional callbacks
 * previously forwarded through NativePages.Chat into both chat screens.
 */
@Stable
internal interface ChatPortActions {
    val shell: ChatShellChromeActions
    val composer: ChatComposerActions
    val queue: ChatQueueControlActions
    val inspect: ChatInspectActions

    companion object {
        fun fromDispatch(dispatch: PocketDispatch): ChatPortActions = DispatchChatPortActions(dispatch)

        fun fromCallbacks(
            onSelectSendMode: (WorkbenchModels.SendActionKind) -> Boolean = { false },
            onClearSteerConflict: () -> Unit = {},
            onSend: (String, String) -> Boolean = { _, _ -> false },
            onUpdateDraft: (String) -> Unit = {},
            onEditTurnAndResend: (String, String) -> Boolean = { _, _ -> false },
            onPollReceipt: (String) -> Unit = {},
            onRefreshStatus: () -> Unit = {},
            onToast: (String) -> Unit = {}
        ): ChatPortActions = CallbackChatPortActions(
            onSelectSendMode = onSelectSendMode,
            onClearSteerConflict = onClearSteerConflict,
            onSend = onSend,
            onUpdateDraft = onUpdateDraft,
            onEditTurnAndResend = onEditTurnAndResend,
            onPollReceipt = onPollReceipt,
            onRefreshStatus = onRefreshStatus,
            onToast = onToast
        )

        val NoOp: ChatPortActions = DispatchChatPortActions { false }
    }
}

@Stable
private class CallbackChatPortActions(
    private val onSelectSendMode: (WorkbenchModels.SendActionKind) -> Boolean,
    private val onClearSteerConflict: () -> Unit,
    private val onSend: (String, String) -> Boolean,
    private val onUpdateDraft: (String) -> Unit,
    private val onEditTurnAndResend: (String, String) -> Boolean,
    private val onPollReceipt: (String) -> Unit,
    private val onRefreshStatus: () -> Unit,
    private val onToast: (String) -> Unit
) : ChatPortActions {

    override val shell: ChatShellChromeActions = object : ChatShellChromeActions by ChatPortActions.NoOp.shell {
        override fun toast(message: String) { onToast(message) }
    }

    override val composer: ChatComposerActions = object : ChatComposerActions by ChatPortActions.NoOp.composer {
        override fun selectSendMode(kind: WorkbenchModels.SendActionKind): Boolean = onSelectSendMode(kind)
        override fun send(text: String, wireMode: String): Boolean = onSend(text, wireMode)
        override fun updateDraft(text: String) { onUpdateDraft(text) }
        override fun clearSteerConflict() { onClearSteerConflict() }
        override fun editTurnAndResend(turnId: String, text: String): Boolean = onEditTurnAndResend(turnId, text)
    }

    override val queue: ChatQueueControlActions = object : ChatQueueControlActions by ChatPortActions.NoOp.queue {
        override fun refreshStatus() { onRefreshStatus() }
        override fun pollReceipt(opId: String) { onPollReceipt(opId) }
    }

    override val inspect: ChatInspectActions = ChatPortActions.NoOp.inspect
}

@Stable
private class DispatchChatPortActions(
    private val dispatch: PocketDispatch
) : ChatPortActions {

    override val shell: ChatShellChromeActions = object : ChatShellChromeActions {
        override fun back() { dispatch(PocketIntent.Back) }
        override fun toggleNight() { dispatch(PocketIntent.ToggleNight) }
        override fun cyclePalette() { dispatch(PocketIntent.CyclePalette) }
        override fun cycleStreamPace() { dispatch(PocketIntent.CycleStreamPace) }
        override fun toggleMapMode() { dispatch(PocketIntent.ToggleMapMode) }
        override fun toggleLandscape() { dispatch(PocketIntent.ToggleLandscape) }
        override fun openTelemetry() { dispatch(PocketIntent.OpenTelemetry) }
        override fun openSettings() { dispatch(PocketIntent.OpenSettings) }
        override fun openAppUpdate() { dispatch(PocketIntent.OpenAppUpdate) }
        override fun sessionMenu(open: Boolean) { dispatch(PocketIntent.SessionMenu(open)) }
        override fun toast(message: String) { dispatch(PocketIntent.Toast(message)) }
    }

    override val composer: ChatComposerActions = object : ChatComposerActions {
        override fun pickAttachment(imageOnly: Boolean) { dispatch(PocketIntent.PickAttachment(imageOnly)) }
        override fun retryAttachment(localId: String) { dispatch(PocketIntent.RetryAttachment(localId)) }
        override fun removeAttachment(localId: String) { dispatch(PocketIntent.RemoveAttachment(localId)) }
        override fun selectSendMode(kind: WorkbenchModels.SendActionKind): Boolean =
            dispatch(PocketIntent.SelectSendMode(kind))
        override fun draftEditor(open: Boolean) { dispatch(PocketIntent.DraftEditor(open)) }
        override fun send(text: String, wireMode: String): Boolean =
            dispatch(PocketIntent.Send(text, wireMode))
        override fun updateDraft(text: String) { dispatch(PocketIntent.UpdateDraft(text)) }
        override fun clearSteerConflict() { dispatch(PocketIntent.ClearSteerConflict) }
        override fun editTurnAndResend(turnId: String, text: String): Boolean =
            dispatch(PocketIntent.EditTurnAndResend(turnId, text))
    }

    override val queue: ChatQueueControlActions = object : ChatQueueControlActions {
        override fun stop() { dispatch(PocketIntent.Stop) }
        override fun refreshSession() { dispatch(PocketIntent.RefreshSession) }
        override fun refreshStatus() { dispatch(PocketIntent.RefreshStatus) }
        override fun loadOlder() { dispatch(PocketIntent.LoadOlder) }
        override fun cancelQueuedOp(opId: String) { dispatch(PocketIntent.CancelQueuedOp(opId)) }
        override fun promoteQueued(item: QueuedOperationItem) { dispatch(PocketIntent.PromoteQueuedOp(item)) }
        override fun cancelQueuedOnly(item: QueuedOperationItem) { dispatch(PocketIntent.CancelQueuedOnly(item)) }
        override fun pauseAndEditLastInput(
            queuedOpId: String?,
            fallbackText: String,
            onRestored: (String) -> Unit
        ) {
            dispatch(PocketIntent.PauseAndEditLastInput(queuedOpId, fallbackText, onRestored))
        }
        override fun skipPendingOp(opId: String) { dispatch(PocketIntent.SkipPendingOp(opId)) }
        override fun pollReceipt(opId: String) { dispatch(PocketIntent.PollReceipt(opId)) }
    }

    override val inspect: ChatInspectActions = object : ChatInspectActions {
        override fun rename(title: String) { dispatch(PocketIntent.Rename(title)) }
        override fun fetchOutline() { dispatch(PocketIntent.FetchOutline) }
        override fun jumpToUnloadedAnchor(anchorId: String, onComplete: (Boolean) -> Unit) {
            dispatch(PocketIntent.JumpToUnloadedAnchor(anchorId, onComplete))
        }
        override fun fetchModelSettings() { dispatch(PocketIntent.FetchModelSettings) }
        override fun saveModelSettings(model: String, effort: String, onComplete: (Boolean) -> Unit) {
            dispatch(PocketIntent.SaveModelSettings(model, effort, onComplete))
        }
        override fun fetchAiStudioConfig() { dispatch(PocketIntent.FetchAiStudioConfig) }
        override fun patchAiStudioConfig(
            before: AiStudioConfigState,
            after: AiStudioConfigState,
            onDone: (Boolean) -> Unit
        ) {
            dispatch(PocketIntent.PatchAiStudioConfig(before, after, onDone))
        }
        override fun performAiStudioTurnAction(
            action: AiStudioTurnAction,
            turnIndex: Int,
            text: String?,
            onDone: (Boolean) -> Unit
        ) {
            dispatch(PocketIntent.PerformAiStudioTurnAction(action, turnIndex, text, onDone))
        }
        override fun saveXmlTagRules(rules: List<XmlTagRule>) { dispatch(PocketIntent.SaveXmlTagRules(rules)) }
        override fun resetXmlTagRules() { dispatch(PocketIntent.ResetXmlTagRules) }
        override fun fetchSessionTelemetry(scope: String, force: Boolean) {
            dispatch(PocketIntent.FetchSessionTelemetry(scope, force))
        }
        override fun loadMoreTelemetrySteps() { dispatch(PocketIntent.LoadMoreTelemetrySteps) }
        override fun selectFixtureScenario(scenario: WorkbenchModels.FixtureScenario) {
            dispatch(PocketIntent.SelectFixtureScenario(scenario))
        }
        override fun openProcess(turnId: String) { dispatch(PocketIntent.OpenProcess(turnId)) }
        override fun openSubagentSession(session: PocketModels.SessionItem) {
            dispatch(PocketIntent.OpenSubagentSession(session.id.orEmpty()))
        }
    }
}

/**
 * Immutable read-only projection of all derived headless state needed by any chat skin.
 */
@Immutable
internal data class ChatPortSnapshot(
    val sessionId: String,
    val session: SessionProjection,
    val isSecondarySession: Boolean,
    val isAiStudioSession: Boolean,
    val sessionRunning: Boolean,
    val online: Boolean,
    val subagents: SubagentCounts,
    val subagentLiveTitle: String,
    val subagentLiveDetail: String,
    val allowsAttachments: Boolean,
    val canInPlaceEdit: Boolean,
    val hasModelSettings: Boolean,
    val sendControls: WorkbenchModels.SendControlMatrix,
    val effectiveSendMode: WorkbenchModels.SendActionKind,
    val userPickedSendMode: Boolean,
    val editBanner: ChatEditBannerState,
    val inputText: String,
    val sending: Boolean,
    val sendingOperationId: String?,
    val pureReadingMode: Boolean,
    val useMapMode: Boolean,
    val chromeState: ImmersiveChromeState,
    val composerFocused: Boolean,
    val bottomTuckLocked: Boolean,
    val topChromeTuckEnabled: Boolean,
    val bottomChromeTuckEnabled: Boolean,
    val ambientPulse: AmbientPulseSignal
) {
    companion object {
        private val ACTIVE_TOOL_STATES = setOf("running", "streaming", "in_progress")

        fun project(
            state: ChatProjection,
            session: SessionProjection,
            inputText: String,
            effectiveSendMode: WorkbenchModels.SendActionKind,
            userPickedSendMode: Boolean,
            editBanner: ChatEditBannerState,
            pureReadingMode: Boolean,
            chromeState: ImmersiveChromeState,
            composerFocused: Boolean,
            imeVisible: Boolean,
            showHeaderMenu: Boolean,
            subagentNowMs: Long = System.currentTimeMillis()
        ): ChatPortSnapshot {
            val isSecondary = session.isSecondarySession()
            val running = isChatSessionRunning(state.chatStatus, session.status, state.runProgress)
            val subagents = session.subagentCounts(state.runProgress)
            val (liveTitle, liveDetail) = if (isSecondary) {
                resolveSubagentLiveProgressCardInfo(state, running, subagentNowMs)
            } else {
                "" to ""
            }
            val activeBanner = ChatEditBannerCoordinator.activeForSession(editBanner, session.id)
            val bottomTuckLocked = ChatChromeTuckPolicy.resolveBottomChromeTuckLock(
                imeVisible = imeVisible,
                composerFocused = composerFocused,
                hasActiveEditBanner = activeBanner.isActive
            )
            val reconciledChrome = ChatChromeTuckPolicy.reconcileChromeState(
                current = chromeState,
                pureReadingMode = pureReadingMode,
                useMapMode = state.useMapMode,
                bottomTuckLocked = bottomTuckLocked
            )
            val activeTools = state.liveTools.count {
                it.state.trim().lowercase(Locale.ROOT) in ACTIVE_TOOL_STATES
            }
            val pulse = projectAmbientPulse(
                chatStatus = state.chatStatus,
                activeToolCount = activeTools,
                queuedCount = state.queuedOperations.size,
                charsPerSec = state.sessionContext?.charsPerSec ?: 0.0
            )
            return ChatPortSnapshot(
                sessionId = session.id,
                session = session,
                isSecondarySession = isSecondary,
                isAiStudioSession = session.agent == "aistudio",
                sessionRunning = running,
                online = state.connMeta.online,
                subagents = subagents,
                subagentLiveTitle = liveTitle,
                subagentLiveDetail = liveDetail,
                allowsAttachments = PlatformRendererRegistry.resolve(session.agent).allowsAttachments,
                canInPlaceEdit = SessionCapabilities.supportsEditAndResend(session.capabilities),
                hasModelSettings = SessionCapabilities.supportsModelSettings(session.capabilities),
                sendControls = state.sendControls,
                effectiveSendMode = effectiveSendMode,
                userPickedSendMode = userPickedSendMode,
                editBanner = activeBanner,
                inputText = inputText,
                sending = state.sending,
                sendingOperationId = state.sendingOperationId,
                pureReadingMode = pureReadingMode,
                useMapMode = state.useMapMode,
                chromeState = reconciledChrome,
                composerFocused = composerFocused,
                bottomTuckLocked = bottomTuckLocked,
                topChromeTuckEnabled = ChatChromeTuckPolicy.resolveTopChromeTuckEnabled(
                    pureReadingMode = pureReadingMode,
                    useMapMode = state.useMapMode,
                    showHeaderMenu = showHeaderMenu
                ),
                bottomChromeTuckEnabled = ChatChromeTuckPolicy.resolveBottomChromeTuckEnabled(
                    pureReadingMode = pureReadingMode,
                    useMapMode = state.useMapMode,
                    bottomTuckLocked = bottomTuckLocked
                ),
                ambientPulse = pulse
            )
        }
    }
}

@Stable
internal interface ChatPort {
    val snapshot: ChatPortSnapshot
    val actions: ChatPortActions
    val resources: ChatResources
    val continuity: ChatContinuity
}
