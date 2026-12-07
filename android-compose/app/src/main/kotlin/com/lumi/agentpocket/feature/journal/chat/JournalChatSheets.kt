package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog

@Composable
internal fun JournalRunProgressSheet(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    onToast: (String) -> Unit,
) {
    val night = state.nightMode
    val palette = state.themePalette
    var showRunProgressSheet by continuity.showRunProgressSheet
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
            platform = session.agent,
            chatStatus = state.chatStatus,
            snapshot = progressSnapshot,
            liveTools = state.liveTools,
            planSteps = state.planSteps,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { showRunProgressSheet = false },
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
}

@Composable
internal fun JournalModelSheets(
    state: ChatProjection,
    continuity: ChatContinuity,
    hasModelSettings: Boolean,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onRefreshStatus: () -> Unit,
    onFetchSessionTelemetry: (String, Boolean) -> Unit,
    onLoadMoreTelemetrySteps: () -> Unit,
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onToast: (String) -> Unit,
) {
    val night = state.nightMode
    val palette = state.themePalette
    var showModelSettingsSheet by continuity.showModelSettingsSheet
    var showQuickModelSheet by continuity.showQuickModelSheet
    if (showQuickModelSheet) {
        QuickModelThinkingSheet(
            state = state,
            night = night,
            palette = palette,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onDismiss = { showQuickModelSheet = false }
        )
    }

    if (showModelSettingsSheet) {
        UnifiedModelQuotaContextSheet(
            state = state,
            hasModelSettings = hasModelSettings,
            night = night,
            palette = palette,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onRefreshStatus = onRefreshStatus,
            onFetchSessionTelemetry = onFetchSessionTelemetry,
            onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
            onSelectFixtureScenario = onSelectFixtureScenario,
            onToast = onToast,
            onDismiss = { showModelSettingsSheet = false }
        )
    }
}

@Composable
internal fun JournalComposerSheets(
    state: ChatProjection,
    continuity: ChatContinuity,
    sendMode: WorkbenchModels.SendActionKind,
    onPickSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    onSubmitDraft: (String, WorkbenchModels.SendActionKind) -> Boolean,
    allowsAttachments: Boolean,
    onUpdateDraft: (String) -> Unit,
    onPickAttachment: (Boolean) -> Unit,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onDraftEditor: (Boolean) -> Unit,
) {
    val night = state.nightMode
    val palette = state.themePalette
    val ink = JournalPaper.ink(night)
    val controls = state.sendControls
    var showAttachSheet by continuity.showAttachSheet
    val showLongEditor by continuity.showLongEditor
    val sessionSending = state.sending
    if (showLongEditor) {
        PaperDraftEditorSheet(
            continuity = continuity,
            draft = state.activeDraft,
            controls = controls,
            sendMode = sendMode,
            onSendModeChange = onPickSendMode,
            pendingAttachments = if (allowsAttachments) state.pendingAttachments else emptyList(),
            sending = sessionSending,
            night = night,
            palette = palette,
            onDraftChange = onUpdateDraft,
            onPickImage = if (allowsAttachments) { { onPickAttachment(true) } } else null,
            onPickFile = if (allowsAttachments) { { onPickAttachment(false) } } else null,
            onRetryAttachment = onRetryAttachment,
            onRemoveAttachment = onRemoveAttachment,
            onSendAction = { actionKind ->
                if (onSubmitDraft(state.activeDraft.text, actionKind)) onDraftEditor(false)
            },
            onDismiss = { onDraftEditor(false) }
        )
    }

    if (showAttachSheet && allowsAttachments) {
        JournalBottomSheet(onDismissRequest = { showAttachSheet = false }, night = night, palette = palette) {
            Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 26.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.chat_paper_attach_sheet_title), fontSize = 17.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.weight(1f))
                    JournalCloseButton(night = night, onClick = { showAttachSheet = false })
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .journalCard(night = night, cornerRadius = 6.dp, stackedShadow = false)
                        .clickable { showAttachSheet = false; onPickAttachment(true) }
                        .padding(horizontal = 14.dp, vertical = 13.dp)
                ) {
                    Text(stringResource(R.string.chat_attach_pick_image), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ink)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .journalCard(night = night, cornerRadius = 6.dp, stackedShadow = false)
                        .clickable { showAttachSheet = false; onPickAttachment(false) }
                        .padding(horizontal = 14.dp, vertical = 13.dp)
                ) {
                    Text(stringResource(R.string.chat_attach_pick_file), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ink)
                }
            }
        }
    }
}

@Composable
internal fun JournalSessionSheets(
    state: ChatProjection,
    session: SessionProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    onRename: (String) -> Unit,
    onOpenSubagentSession: (PocketModels.SessionItem) -> Unit,
    onToast: (String) -> Unit,
) {
    val night = state.nightMode
    val palette = state.themePalette
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)
    var showRenameDialog by continuity.showRenameDialog
    var showSubagentsSheet by continuity.showSubagentsSheet
    if (showRenameDialog) {
        var alias by remember { mutableStateOf(session.displayTitle) }
        LocalizedAlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = JournalPaper.page(night),
            titleContentColor = ink,
            textContentColor = ink,
            shape = RoundedCornerShape(8.dp),
            title = { Text(stringResource(R.string.chat_paper_rename_title), fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_rename_placeholder), color = inkMuted) },
                    shape = RoundedCornerShape(6.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = stamp,
                        unfocusedBorderColor = rule,
                        focusedContainerColor = JournalPaper.card(night),
                        unfocusedContainerColor = JournalPaper.card(night),
                        focusedTextColor = ink,
                        unfocusedTextColor = ink
                    )
                )
            },
            confirmButton = { TextButton(onClick = { showRenameDialog = false; onRename(alias) }) { Text(stringResource(R.string.common_save), color = seal, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text(stringResource(R.string.common_cancel), color = inkMuted) } }
        )
    }

    if (showSubagentsSheet) {
        SubagentInspectorSheet(
            parentSessionId = session.id,
            resources = resources,
            night = night,
            palette = palette,
            onOpenAsChat = { child ->
                showSubagentsSheet = false
                onOpenSubagentSession(child)
            },
            onToast = onToast,
            onDismiss = { showSubagentsSheet = false }
        )
    }
}

@Composable
internal fun JournalAiStudioSettingsSheets(
    state: ChatProjection,
    showAiStudioControlSheet: Boolean,
    onShowAiStudioControl: (Boolean) -> Unit,
    showXmlTagRulesSheet: Boolean,
    onShowXmlTagRules: (Boolean) -> Unit,
    onFetchAiStudioConfig: () -> Unit,
    onPatchAiStudioConfig: (AiStudioConfigState, AiStudioConfigState, (Boolean) -> Unit) -> Unit,
    onSaveXmlTagRules: (List<XmlTagRule>) -> Unit,
    onResetXmlTagRules: () -> Unit,
) {
    val night = state.nightMode
    val palette = state.themePalette
    if (showAiStudioControlSheet) {
        AiStudioControlSheet(
            config = state.aiStudioConfig,
            loading = state.aiStudioConfigLoading,
            saving = state.aiStudioConfigSaving,
            night = night,
            palette = palette,
            onRefresh = onFetchAiStudioConfig,
            onSave = { before, after ->
                onPatchAiStudioConfig(before, after) { ok ->
                    if (ok) onShowAiStudioControl(false)
                }
            },
            onOpenTagRules = {
                onShowAiStudioControl(false)
                onShowXmlTagRules(true)
            },
            onDismiss = { onShowAiStudioControl(false) }
        )
    }

    if (showXmlTagRulesSheet) {
        XmlTagRulesSheet(
            rules = state.xmlTagRules,
            night = night,
            palette = palette,
            onSave = { nextRules ->
                onSaveXmlTagRules(nextRules)
                onShowXmlTagRules(false)
            },
            onResetDefaults = onResetXmlTagRules,
            onDismiss = { onShowXmlTagRules(false) }
        )
    }
}
