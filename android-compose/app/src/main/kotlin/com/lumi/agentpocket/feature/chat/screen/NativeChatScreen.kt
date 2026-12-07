package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

internal val LocalNativeTurnReceiptController = compositionLocalOf<ChatScreenController?> { null }

@Composable
internal fun NativeChatScreen(
    state: ChatProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    dispatch: PocketDispatch,
    paper: Boolean
) {
    val actions = key(continuity, state.activeSession?.id) {
        val latestDispatch = rememberUpdatedState(dispatch)
        remember { ChatPortActions.fromDispatch { intent -> latestDispatch.value(intent) } }
    }
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val orchestrator = rememberChatPortOrchestrator(
        state = state,
        resources = resources,
        continuity = continuity,
        actions = actions,
        imeVisible = WindowInsets.ime.getBottom(density) > 0,
        onImeDismissed = { focusManager.clearFocus(force = false) }
    ) ?: return
    val controller = rememberChatScreenController(state, orchestrator)
    androidx.compose.runtime.DisposableEffect(continuity, orchestrator) {
        val jump: (String?) -> Unit = orchestrator::requestJumpToMessage
        continuity.jumpToMessage = jump
        onDispose {
            if (continuity.jumpToMessage === jump) continuity.jumpToMessage = null
        }
    }
    BackHandler(enabled = LocalChatPaneFocused.current && (controller.snapshot.pureReadingMode || controller.search.open)) {
        if (controller.search.open) controller.search.onClose() else orchestrator.setPureReadingMode(false)
    }
    val maxContentWidth = LocalPadChatMaxWidth.current
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val snapshot = controller.snapshot
    val shell = controller.actions.shell
    val composer = controller.actions.composer
    val queue = controller.actions.queue
    val inspect = controller.actions.inspect
    CompositionLocalProvider(LocalNativeTurnReceiptController provides controller) {
        UnifiedChatScreen(
            state = state,
            resources = resources,
            continuity = continuity,
            controller = controller,
            maxContentWidth = maxContentWidth,
            topBarContent = { edgeLevel, onMeasuredHeight ->
                Box(modifier = Modifier.fillMaxWidth()) {
                    UnifiedChatTopBar(
                        state = state,
                        continuity = continuity,
                        onBack = shell::back,
                        onToggleNight = shell::toggleNight,
                        onCyclePalette = shell::cyclePalette,
                        onCycleStreamPace = shell::cycleStreamPace,
                        onSelectEdgeHandleSide = shell::selectEdgeHandleSide,
                        onToggleMapMode = shell::toggleMapMode,
                        onToggleLandscape = shell::toggleLandscape,
                        onOpenSettings = shell::openSettings,
                        onOpenAppUpdate = shell::openAppUpdate,
                        onStop = queue::stop,
                        onSessionMenu = shell::sessionMenu,
                        onFetchOutline = inspect::fetchOutline,
                        onOpenModelPanel = controller::openModelPanel,
                        onOpenContextPanel = controller::openContextPanel,
                        onRefreshStatus = queue::refreshStatus,
                        session = snapshot.session,
                        pureReadingMode = snapshot.pureReadingMode,
                        onReadingModeChange = orchestrator::setPureReadingMode,
                        onHeightChange = onMeasuredHeight,
                        browserPreview = {
                            state.browserViewport?.let {
                                BrowserPreviewCard(it, resources::browserFrame, state.nightMode, state.themePalette)
                            }
                        },
                        statusTopDp = statusTopDp,
                        hasModelSettings = snapshot.hasModelSettings,
                        onOpenSessionInfo = { controller.panels.sessionInfo = true },
                        onOpenSearch = controller::openSearch,
                        onOpenAiStudioControls = controller::openRemoteModelControls,
                        onOpenCodexPermissions = controller::openPermissionEditor,
                        onOpenAntigravityPermissions = controller::openPermissionEditor,
                        onOpenXmlTagRules = { controller.panels.xmlRules = true },
                        subagents = snapshot.subagents,
                        chromeTuck = null,
                        edgeLevel = edgeLevel,
                        maxContentWidth = maxContentWidth,
                    )
                }
            },
            composerContent = { edgeLevel, onMeasuredHeight ->
                Box(modifier = Modifier.fillMaxWidth()) {
                    UnifiedChatComposer(
                        state = state,
                        continuity = continuity,
                        onStop = queue::stop,
                        onClearGoal = queue::clearGoal,
                        onRetryAttachment = composer::retryAttachment,
                        onRemoveAttachment = composer::removeAttachment,
                        onDraftEditor = composer::draftEditor,
                        onSlashModel = controller::openSlashModel,
                        onUpdateDraft = composer::updateDraft,
                        onClearSteerConflict = composer::clearSteerConflict,
                        onRefreshSession = queue::refreshSession,
                        onPromoteQueued = queue::promoteQueued,
                        onCancelQueuedOnly = queue::cancelQueuedOnly,
                        onPauseAndEditLastInput = queue::pauseAndEditLastInput,
                        onPollReceipt = queue::pollReceipt,
                        session = snapshot.session,
                        pureReadingMode = snapshot.pureReadingMode,
                        onHeightChange = onMeasuredHeight,
                        canInPlaceEdit = snapshot.canInPlaceEdit,
                        sendMode = snapshot.effectiveSendMode,
                        selectSendMode = orchestrator::selectSendMode,
                        submitDraft = orchestrator::submitDraft,
                        allowsAttachments = snapshot.allowsAttachments,
                        inputText = snapshot.inputText,
                        activeBanner = orchestrator.activeComposerBanner,
                        chromeTuck = null,
                        subagents = snapshot.subagents,
                        onInputFocusChange = orchestrator::setComposerFocused,
                        onToast = shell::toast,
                        edgeLevel = edgeLevel,
                        maxContentWidth = maxContentWidth,
                    )
                }
            },
            outlineSheetContent = {
                UnifiedOutlineSheet(
                    state = state,
                    continuity = continuity,
                    onJump = orchestrator::requestJumpToMessage,
                    onJumpToUnloadedAnchor = inspect::jumpToUnloadedAnchor,
                    onLoadOlder = queue::loadOlder,
                    onToggleMapMode = shell::toggleMapMode,
                )
            },
        )
    }
    NativeTurnInspector(controller, resources, paper)
    NativeChatSheets(controller, resources)
}

internal inline fun <T> renderNativeChatLayout(
    tokens: PocketSkinTokens,
    useMapMode: Boolean,
    actions: T,
    archipelago: (T) -> Unit,
    journal: (T) -> Unit
) {
    if (!tokens.floatingChrome && !useMapMode) journal(actions) else archipelago(actions)
}

internal inline fun <T> renderNativeChatLayout(
    paper: Boolean,
    useMapMode: Boolean,
    actions: T,
    archipelago: (T) -> Unit,
    journal: (T) -> Unit
) = renderNativeChatLayout(
    tokens = PocketSkinRegistry.resolveLegacySkinTokens(editorialSurface = paper, night = false),
    useMapMode = useMapMode,
    actions = actions,
    archipelago = archipelago,
    journal = journal
)
