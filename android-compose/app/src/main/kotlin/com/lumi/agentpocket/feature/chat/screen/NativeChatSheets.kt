package com.lumi.agentpocket

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/** Native overlays are mounted beside the layout and its theme-owned stream slot. */
@Composable
internal fun NativeChatSheets(controller: ChatScreenController, resources: ChatResources) {
    val state = controller.state
    val snapshot = controller.snapshot
    val session = controller.session
    val continuity = controller.continuity
    val panels = controller.panels
    val shell = controller.actions.shell
    val inspect = controller.actions.inspect
    val queue = controller.actions.queue
    val composer = controller.actions.composer
    val night = state.nightMode
    val palette = state.themePalette
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    var showRenameDialog by continuity.showRenameDialog
    var showSubagentsSheet by continuity.showSubagentsSheet
    var showRunProgressSheet by continuity.showRunProgressSheet
    var openedAttachment by continuity.openedAttachment
    var openedRichMedia by continuity.openedRichMedia
    val readerRequest = continuity.openedReaderRequest.value
    val dockedProgressDiff = showRunProgressSheet && readerRequest is ReaderSheetRequest.ToolChildDiff &&
        LocalShellAuxiliaryDock.current != null

    ChatGoalInspectorHost(
        state = state,
        snapshot = snapshot,
        continuity = continuity,
        onSend = composer::send,
        onStop = queue::stop,
        onClearGoal = queue::clearGoal,
        onPauseAndEditLastInput = queue::pauseAndEditLastInput,
        onUpdateDraft = composer::updateDraft,
    )

    ChatScheduledTasksSheetHost(
        state = state,
        continuity = continuity,
    )

    ChatSessionDocsSheetHost(
        state = state,
        session = session,
        continuity = continuity,
    )

    if (showRunProgressSheet) {
        val progressSnapshot = state.runProgress ?: state.lastCompletedRunProgress
        val progressActive = state.chatStatus in setOf("running", "waiting", "streaming")
        val turnAnchorMessageId = remember(state.mapData.turns, progressSnapshot?.turnId, progressSnapshot?.platform, progressActive) {
            RunProgressModels.resolveRunProgressTraceMessageId(
                turns = state.mapData.turns,
                snapshot = progressSnapshot,
                active = progressActive
            )
        }
        RunProgressDetailSheet(
            platform = session.streamSource,
            chatStatus = state.chatStatus,
            snapshot = progressSnapshot,
            liveTools = state.liveTools,
            planSteps = state.planSteps,
            night = night,
            palette = palette,
            onToast = shell::toast,
            onDismiss = { showRunProgressSheet = false },
            coveredByDockedReader = dockedProgressDiff,
            onOpenFileDiff = { activityId, child ->
                continuity.openedReaderRequest.value = ReaderSheetRequest.ToolChildDiff(
                    sessionId = session.id,
                    activityId = activityId,
                    childId = child.id,
                    fileName = child.target.orEmpty().ifBlank { child.id },
                    op = child.fileOpWireValue(),
                    added = child.added,
                    removed = child.removed
                )
            },
            turnAnchorMessageId = turnAnchorMessageId
        )
    }

    NativeChatModelSheets(controller)

    NativeChatDraftSheets(controller)

    if (showRenameDialog) {
        ChatRenameDialog(session, panels, skinTokens, onClose = {
            showRenameDialog = false
            panels.renameDraft = null
        }, onRename = inspect::rename)
    }

    if (showSubagentsSheet) {
        SubagentInspectorSheet(
            parentSessionId = session.id,
            resources = resources,
            night = night,
            palette = palette,
            onOpenAsChat = { child ->
                showSubagentsSheet = false
                inspect.openSubagentSession(child)
            },
            onToast = shell::toast,
            onDismiss = { showSubagentsSheet = false }
        )
    }

    if (panels.remoteModelControls && session.chatPlatform.opensRemoteModelControls) {
        val remotePlatformExt = remember(session.agent, session.id) {
            PocketExtensionRegistry.resolveChatPlatform(session.agent, session.id)
        }
        if (remotePlatformExt != null) {
            remotePlatformExt.RemoteModelControlsSheet(
                sessionId = session.id,
                onDismiss = { panels.remoteModelControls = false },
                onOpenTagRules = {
                    panels.remoteModelControls = false
                    panels.xmlRules = true
                },
            )
        }
    }

    if (panels.xmlRules) {
        XmlTagRulesSheet(
            rules = state.xmlTagRules,
            night = night,
            palette = palette,
            onSave = { nextRules ->
                inspect.saveXmlTagRules(nextRules)
                panels.xmlRules = false
            },
            onResetDefaults = inspect::resetXmlTagRules,
            onDismiss = { panels.xmlRules = false }
        )
    }

    if (panels.sessionInfo) {
        SessionInfoSheet(
            session = session,
            chatStatus = state.chatStatus,
            subagents = snapshot.subagents,
            environment = state.sessionTelemetry?.environment ?: state.sessionContext?.environment,
            night = night,
            palette = palette,
            onRename = { showRenameDialog = true },
            onOpenCodexPermissions = controller::openPermissionEditor,
            onOpenAntigravityPermissions = controller::openPermissionEditor,
            onToast = shell::toast,
            onDismiss = { panels.sessionInfo = false }
        )
    }

    val permissionsUpdated = {
        queue.refreshStatus()
        inspect.fetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
    }
    when (panels.permissions?.takeIf { it == session.permissionEditor }) {
        ComposerPermissionPlatform.CODEX -> CodexSessionPermissionsSheet(
            sessionId = session.id, night = night, palette = palette,
            onPermissionsUpdated = { permissionsUpdated() }, onToast = shell::toast,
            onDismiss = { panels.permissions = null }
        )
        ComposerPermissionPlatform.ANTIGRAVITY -> AntigravityPermissionsSheet(
            night = night, palette = palette,
            onPermissionsUpdated = { permissionsUpdated() }, onToast = shell::toast,
            onDismiss = { panels.permissions = null }
        )
        null -> Unit
    }

    openedAttachment?.let { AttachmentPreview(it, resources.attachmentHostId, resources::attachment) { openedAttachment = null } }
    openedRichMedia?.let { RichMediaLightboxDialog(it, resources) { openedRichMedia = null } }
    val hostedByPadReaderTab = LocalWindowLayoutClass.current != WindowLayoutClass.Compact && !showRunProgressSheet
    if (!hostedByPadReaderTab) {
        val reviewSentToast = stringResource(R.string.chat_reader_review_sent_toast)
        readerRequest?.let { readerReq ->
            FileAndDiffReaderSheet(
                request = readerReq,
                paper = !skinTokens.capabilities.floatingChrome,
                night = night,
                palette = palette,
                onToast = shell::toast,
                onDismiss = {
                    if (continuity.openedReaderRequest.value == readerReq) continuity.openedReaderRequest.value = null
                },
                dockInChat = !showRunProgressSheet || dockedProgressDiff,
                onSwitchRequest = { next ->
                    continuity.openedReaderRequest.value = next
                },
                onSubmitReviewFeedback = if (readerReq is ReaderSheetRequest.MessageMarkdownDoc && readerReq.sessionId == session.id) {
                    { feedback ->
                        if (composer.send(feedback, snapshot.effectiveSendMode.wireMode)) {
                            shell.toast(reviewSentToast)
                            if (continuity.openedReaderRequest.value == readerReq) {
                                continuity.openedReaderRequest.value = null
                            }
                        }
                    }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun ChatRenameDialog(
    session: SessionProjection,
    panels: ChatPanelState,
    tokens: UiSkinTokens,
    onClose: () -> Unit,
    onRename: (String) -> Unit
) {
    val alias = panels.renameDraft ?: session.displayTitle
    val confirm = { onClose(); onRename(alias) }
    val dialogBg = tokens.colors.modalBg.copy(alpha = tokens.colors.modalBg.alpha.coerceAtLeast(0.95f))
    val titleRes = if (tokens.capabilities.floatingChrome) {
        R.string.chat_rename_dialog_title
    } else {
        R.string.chat_paper_rename_title
    }
    LocalizedAlertDialog(
        onDismissRequest = onClose,
        containerColor = dialogBg,
        titleContentColor = tokens.colors.inkPrimary,
        textContentColor = tokens.colors.inkPrimary,
        shape = tokens.shapes.dialog,
        title = {
            Text(
                text = stringResource(titleRes),
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            OutlinedTextField(
                value = alias,
                onValueChange = { panels.renameDraft = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.chat_rename_placeholder), color = tokens.colors.inkSecondary) },
                shape = tokens.shapes.input,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = tokens.colors.accent,
                    unfocusedBorderColor = tokens.colors.divider,
                    focusedContainerColor = tokens.colors.insetBg,
                    unfocusedContainerColor = tokens.colors.insetBg,
                    focusedTextColor = tokens.colors.inkPrimary,
                    unfocusedTextColor = tokens.colors.inkPrimary,
                    cursorColor = tokens.colors.accent
                )
            )
        },
        confirmButton = {
            TextButton(onClick = confirm) {
                Text(stringResource(R.string.common_save), color = tokens.colors.sealAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.common_cancel), color = tokens.colors.inkSecondary)
            }
        }
    )
}

@Composable
private fun NativeChatModelSheets(controller: ChatScreenController) {
    val state = controller.state
    val continuity = controller.continuity
    val inspect = controller.actions.inspect
    val night = state.nightMode
    val palette = state.themePalette
    var showModelSettingsSheet by continuity.showModelSettingsSheet
    var showQuickModelSheet by continuity.showQuickModelSheet

    if (showQuickModelSheet) {
        QuickModelThinkingSheet(
            state = state,
            night = night,
            palette = palette,
            onFetchModelSettings = inspect::fetchModelSettings,
            onSaveModelSettings = inspect::saveModelSettings,
            onDismiss = { showQuickModelSheet = false }
        )
    }

    // Unified Model, Thinking Effort, Account Quota & Session Context Sheet via Feature Panel Plugin
    if (showModelSettingsSheet) {
        RenderTelemetryPanelPlugin(
            binding = TelemetryPanelBinding(
                state = state,
                hasModelSettings = controller.snapshot.hasModelSettings,
                night = night,
                palette = palette,
                onFetchModelSettings = inspect::fetchModelSettings,
                onSaveModelSettings = inspect::saveModelSettings,
                onRefreshStatus = controller.actions.queue::refreshStatus,
                onFetchSessionTelemetry = inspect::fetchSessionTelemetry,
                onLoadMoreTelemetrySteps = inspect::loadMoreTelemetrySteps,
                onSelectFixtureScenario = inspect::selectFixtureScenario,
                onToast = controller.actions.shell::toast,
                onDismiss = { showModelSettingsSheet = false },
            ),
            gatewayId = state.activeSession?.accountRef?.ifBlank { null } ?: "default",
        )
    }
}

@Composable
private fun NativeChatDraftSheets(controller: ChatScreenController) {
    val state = controller.state
    val orchestrator = controller.orchestrator
    val continuity = controller.continuity
    val composer = controller.actions.composer
    val allowsAttachments = controller.snapshot.allowsAttachments
    if (continuity.showLongEditor.value) {
        val currentEditorText = continuity.editorValue(state.activeDraft).text
        FullScreenDraftEditorSheet(
            continuity = continuity,
            draft = state.activeDraft.copy(text = currentEditorText),
            controls = state.sendControls,
            sendMode = controller.snapshot.effectiveSendMode,
            onSendModeChange = { orchestrator.selectSendMode(it) },
            pendingAttachments = if (allowsAttachments) state.pendingAttachments else emptyList(),
            sending = state.sending,
            night = state.nightMode,
            palette = state.themePalette,
            onDraftChange = composer::updateDraft,
            onPickImage = if (allowsAttachments) { { composer.pickAttachment(true) } } else null,
            onPickFile = if (allowsAttachments) { { composer.pickAttachment(false) } } else null,
            onRetryAttachment = composer::retryAttachment,
            onRemoveAttachment = composer::removeAttachment,
            onSendAction = { kind ->
                if (orchestrator.submitDraft(continuity.editorValue(state.activeDraft).text, kind)) composer.draftEditor(false)
            },
            onDismiss = { composer.draftEditor(false) }
        )
    }

    if (allowsAttachments && continuity.showAttachSheet.value) {
        val dismiss = { continuity.showAttachSheet.value = false }
        val pick: (Boolean) -> Unit = { image ->
            dismiss()
            composer.pickAttachment(image)
        }
        UnifiedAttachmentPicker(
            onDismiss = dismiss,
            onPickImage = { pick(true) },
            onPickFile = { pick(false) },
        )
    }
}
