package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun JournalChatComposer(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    canInPlaceEdit: Boolean,
    allowsAttachments: Boolean,
    sendMode: WorkbenchModels.SendActionKind,
    edgeLevel: () -> Int,
    onHeightChange: (Int) -> Unit,
    onPickSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    onSubmitDraft: (String, WorkbenchModels.SendActionKind) -> Boolean,
    onSlashModel: () -> Unit,
    onUpdateDraft: (String) -> Unit,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onPollReceipt: (String) -> Unit,
    onStop: () -> Unit,
    onClearSteerConflict: () -> Unit,
    onRefreshSession: () -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    subagents: SubagentCounts = SubagentCounts(active = 0, total = 0),
    onInputFocusChange: (Boolean) -> Unit = {},
    onToast: (String) -> Unit = {},
) {
    val night = state.nightMode
    val palette = state.themePalette
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)
    val controls = state.sendControls
    val editorValue = continuity.editorValue(state.activeDraft)
    val inputText = editorValue.text
    var composerBanner by continuity.composerBanner
    val activeBanner = ComposerBannerLogic.activeBannerForSession(composerBanner, session.id)
    val sessionSending = state.sending

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .journalFolio(night, topBar = false, level = edgeLevel)
            .onSizeChanged { onHeightChange(it.height) }
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
    ) {
        JournalEditorialRule(night)
        Spacer(Modifier.height(6.dp))
        LocalHandoffDraftSlot.current(session.id)
        AnimatedVisibility(visible = activeBanner != null) {
            activeBanner?.let { banner ->
                val label = banner.previewLabel(night, ink)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .then(
                            if (banner.kind == ComposerBannerKind.QUOTE) Modifier.journalInset(night, quote = true)
                            else Modifier.journalCard(night, cornerRadius = 4.dp, note = true, stackedShadow = false)
                        )
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (banner.kind == ComposerBannerKind.QUOTE) ink else seal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (canInPlaceEdit && banner.kind != ComposerBannerKind.QUOTE &&
                        banner.turn.status !in setOf("rejected", "cancelled")
                    ) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 4.dp)
                                .clickable {
                                    val nextKind = if (banner.kind == ComposerBannerKind.INPLACE_EDIT) ComposerBannerKind.RE_EDIT else ComposerBannerKind.INPLACE_EDIT
                                    composerBanner = banner.copy(kind = nextKind)
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (banner.kind == ComposerBannerKind.INPLACE_EDIT) R.string.chat_banner_switch_to_new
                                    else R.string.chat_banner_switch_to_inplace
                                ),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ink
                            )
                        }
                    }
                    val cancelBannerDesc = stringResource(R.string.chat_banner_cancel_desc)
                    val cancelDesc = stringResource(R.string.common_cancel)
                    IconButton(
                        onClick = { composerBanner = null },
                        modifier = Modifier.size(22.dp).semantics { contentDescription = cancelBannerDesc }
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = cancelDesc, tint = seal, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        var previewingAttachmentId by remember { mutableStateOf<String?>(null) }
        val previewingAttachment = remember(state.pendingAttachments, previewingAttachmentId) {
            previewingAttachmentId?.let { id ->
                state.pendingAttachments.firstOrNull { it.localId == id && it.supportsImagePreview }
            }
        }
        if (state.pendingAttachments.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 7.dp)) {
                items(state.pendingAttachments, key = { it.localId }) { att ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .journalCard(
                                night = night,
                                cornerRadius = 5.dp,
                                note = true,
                                accentEdge = if (att.state == "error") JournalPaper.margin(night) else null,
                                stackedShadow = false
                            )
                            .padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                    ) {
                        val canPreview = att.supportsImagePreview
                        val previewImageDesc = stringResource(R.string.chat_attachment_preview_image_desc, att.name)
                        val retryUploadDesc = stringResource(R.string.chat_attachment_retry_upload_desc)
                        val removeAttachmentDesc = stringResource(R.string.chat_attachment_remove_desc)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .then(
                                    if (canPreview) {
                                        Modifier
                                            .semantics { contentDescription = previewImageDesc }
                                            .clickable { previewingAttachmentId = att.localId }
                                    } else {
                                        Modifier
                                    }
                                )
                                .padding(horizontal = 2.dp, vertical = 1.dp)
                        ) {
                            if (att.previewThumb != null) {
                                Image(
                                    bitmap = att.previewThumb.asImageBitmap(),
                                    contentDescription = att.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .border(0.6.dp, rule, RoundedCornerShape(4.dp))
                                )
                                Spacer(Modifier.width(6.dp))
                            } else if (att.state == "uploading") {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = stamp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Column {
                                Text(att.name, fontSize = 11.sp, color = ink, maxLines = 1, modifier = Modifier.widthIn(max = 110.dp), overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = ComposerAttachmentPreviewPolicy.localizedStatusBadgeText(att.state, att.uploadProgress, att.error),
                                    fontSize = 10.sp,
                                    color = if (att.state == "error") JournalPaper.margin(night) else if (att.state == "ready") stamp else inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (att.state == "error") {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                stringResource(R.string.common_retry),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = JournalPaper.margin(night),
                                modifier = Modifier
                                    .semantics { contentDescription = retryUploadDesc }
                                    .clickable { onRetryAttachment(att.localId) }
                                    .padding(horizontal = 4.dp)
                            )
                        }
                        IconButton(
                            onClick = { onRemoveAttachment(att.localId) },
                            modifier = Modifier.size(22.dp).semantics { contentDescription = removeAttachmentDesc }
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = removeAttachmentDesc, tint = inkMuted, modifier = Modifier.size(13.dp))
                        }
                    }
                }
            }
        }
        previewingAttachment?.let { target ->
            ComposerImagePreviewDialog(
                attachment = target,
                onDismiss = { previewingAttachmentId = null }
            )
        }

        val canWrite = controls.canQueue || controls.canSteer
        val anyUploading = state.pendingAttachments.any { it.state == "uploading" }
        val hasReadyAtt = state.pendingAttachments.any { it.state == "ready" }
        val canSubmitNow = !sessionSending && !anyUploading && (inputText.isNotBlank() || hasReadyAtt)
        val isReplaying = activeBanner?.kind == ComposerBannerKind.INPLACE_EDIT
        val modeReady = controls.canSend(sendMode, state.pendingAttachments.isNotEmpty())
        val showSteerHint = WorkbenchModels.shouldShowComposerSteerHint(
            sendMode = sendMode,
            controls = controls,
            online = state.connMeta.online
        )

        val latestUserNode = remember(state.mapData.turns) {
            state.mapData.turns.lastOrNull { it.role == "user" && it.fullText.isNotBlank() }
        }
        val canPauseRunningNow = session.writable && state.connMeta.online &&
            SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus) == SessionCapabilities.StopAction.INTERRUPT_TURN
        val hasDraftOrAtt = inputText.isNotBlank() || hasReadyAtt
        val showMorphStop = canPauseRunningNow && !hasDraftOrAtt && !isReplaying

        val triggerPauseAndEdit: () -> Unit = {
            onPauseAndEditLastInput(null, latestUserNode?.fullText.orEmpty()) { restoredText ->
                composerBanner = ComposerBanner(
                    sessionId = session.id,
                    kind = ComposerBannerKind.RE_EDIT,
                    turn = PocketModels.TurnNode().apply {
                        role = "user"
                        fullText = restoredText
                        status = "cancelled"
                    }
                )
            }
        }

        PendingInteractionChatDock(
            sessionId = session.id,
            night = night,
            palette = palette,
            paper = true,
            onToast = onToast
        )

        val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
        val goalCardState = resolveGoalTaskCardState(
            sessionId = session.id,
            chatStatus = state.chatStatus,
            sessionStatus = state.activeSession?.status,
            streamCursorNotice = state.streamCursorNotice,
            runProgress = state.runProgress,
            planSteps = state.planSteps,
            receiptGroups = slashReceipts,
            sessionSubagentCounts = subagents,
            sessionGoal = state.sessionGoal
        )
        if (goalCardState.active) {
            GoalTaskStatusCard(
                sessionId = session.id,
                cardState = goalCardState,
                turnStartedAt = state.sessionGoal?.startedAt?.ifBlank { null } ?: state.runProgress?.turnStartedAt,
                paper = true,
                night = night,
                palette = palette,
                onOpenFullProgress = { continuity.showRunProgressSheet.value = true },
                onOpenSubagents = { continuity.showSubagentsSheet.value = true },
                canStopAndEdit = canPauseRunningNow,
                onStopAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null,
                onStopTurn = if (canPauseRunningNow) onStop else null,
                expandRequestNonce = continuity.goalCardExpandNonce.intValue
            )
        }
        if (!goalCardState.suppressStreamingProgressBar) {
            StreamingProgressBar(
                platform = session.agent,
                chatStatus = state.chatStatus,
                streamCursorStatus = state.streamCursorStatus,
                runProgress = state.runProgress,
                liveTools = state.liveTools,
                planSteps = state.planSteps,
                night = night,
                palette = palette,
                onOpenFullSheet = { continuity.showRunProgressSheet.value = true },
                onPauseAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null,
                onStopTurn = if (canPauseRunningNow && hasDraftOrAtt) onStop else null,
                streamCursorNotice = state.streamCursorNotice
            )
        }

        AnimatedVisibility(visible = !state.steerConflict.isNullOrBlank()) {
            state.steerConflict?.let { conflictMsg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .journalCard(night = night, cornerRadius = 4.dp, note = true, accentEdge = JournalPaper.warn(night), stackedShadow = false)
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(conflictMsg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = JournalPaper.warn(night), modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.chat_refresh_status),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = stamp,
                        modifier = Modifier.clickable { onClearSteerConflict(); onRefreshSession() }.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }

        if (state.queuedOperations.isNotEmpty()) {
            QueuedMessagesTray(
                items = state.queuedOperations,
                canCancelQueued = controls.canCancelQueued,
                supportsSteer = controls.steerDeclared,
                busyOperations = state.busyQueuedOperations,
                writable = session.writable,
                online = state.connMeta.online,
                night = night,
                palette = palette,
                onPromoteQueued = onPromoteQueued,
                onEditQueued = { item ->
                    onPauseAndEditLastInput(item.operationId, item.text) { restoredText ->
                        composerBanner = ComposerBanner(
                            sessionId = session.id,
                            kind = ComposerBannerKind.RE_EDIT,
                            turn = PocketModels.TurnNode().apply {
                                role = "user"
                                fullText = restoredText
                                status = "cancelled"
                            }
                        )
                    }
                },
                onCancelQueuedOnly = onCancelQueuedOnly,
                onPollReceipt = { opId -> onPollReceipt(opId) }
            )
        }

        val messageEnabled = canSubmitNow && if (isReplaying) {
            session.writable && state.connMeta.online && inputText.isNotBlank()
        } else modeReady

        val slash = SlashComposerSlot(state, session, continuity, true, onUpdateDraft, onSlashModel,
            { onSubmitDraft(inputText, sendMode) }, messageEnabled)
        val sendEnabled = messageEnabled || slash.handlesSubmit

        AnimatedVisibility(
            visible = showSteerHint,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp)
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(JournalPaper.warn(night)))
                Text(controls.steerReason, fontSize = 10.5.sp, color = inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        val inputFieldDesc = stringResource(R.string.chat_composer_input_desc)
        val attachDesc = stringResource(R.string.chat_composer_attach_desc)
        val slashDesc = stringResource(R.string.chat_composer_slash_desc)
        val expandEditorDesc = stringResource(R.string.chat_composer_expand_editor_desc)
        val interruptTurnDesc = stringResource(R.string.chat_composer_interrupt_turn_desc)
        val sendBtnDesc = when {
            isReplaying -> stringResource(R.string.chat_composer_replay_inplace_desc)
            sendMode == WorkbenchModels.SendActionKind.STEER -> stringResource(R.string.chat_composer_send_steer_desc)
            else -> stringResource(R.string.chat_composer_send_queue_desc)
        }
        val readOnlyOrOfflinePlaceholder = stringResource(
            if (!state.connMeta.online) R.string.chat_composer_offline_draft else R.string.chat_composer_readonly_session
        )
        // 100% full-width stationery writing area + clean bottom tool strip (`+`, `/`, `⤢` ... send; 0 GlassProbe)
        var paperFieldFocused by remember { mutableStateOf(false) }
        val paperInputShape = RoundedCornerShape(6.dp)
        BasicTextField(
            value = editorValue,
            onValueChange = { continuity.edit(it, state.activeDraft, onUpdateDraft) },
            keyboardOptions = slash.options,
            keyboardActions = slash.actions,
            minLines = 1,
            maxLines = 5,
            textStyle = TextStyle(
                color = ink,
                fontSize = 15.sp,
                lineHeight = 21.sp
            ),
            cursorBrush = SolidColor(seal),
            modifier = Modifier
                .focusRequester(continuity.composerFocus)
                .fillMaxWidth()
                .clip(paperInputShape)
                .background(JournalPaper.page(night))
                .border(
                    width = if (paperFieldFocused) 1.4.dp else 0.9.dp,
                    color = if (paperFieldFocused) stamp else rule,
                    shape = paperInputShape
                )
                .semantics { contentDescription = inputFieldDesc }
                .then(slash.keyModifier)
                .onFocusChanged {
                    paperFieldFocused = it.isFocused
                    onInputFocusChange(it.isFocused)
                },
            decorationBox = { innerTextField ->
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                        .heightIn(min = 24.dp)
                ) {
                    if (editorValue.text.isEmpty() && !canWrite) {
                        Text(
                            text = readOnlyOrOfflinePlaceholder,
                            fontSize = 13.5.sp,
                            color = inkMuted
                        )
                    }
                    innerTextField()
                }
            }
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = ComposerToolbarMetrics.TOOLBAR_VERTICAL_PADDING_DP.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.LEFT_GROUP_SPACING_DP.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (allowsAttachments) {
                    ComposerMicroTooltipAnchor(
                        tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.ATTACH)),
                        paper = true,
                        night = night,
                        palette = palette,
                        clickEnabled = controls.canQueue,
                        onClick = { continuity.showAttachSheet.value = true },
                        modifier = Modifier
                            .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .journalIconButton(night = night, cornerRadius = 7.dp)
                            .semantics { contentDescription = attachDesc }
                    ) { _ ->
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = null,
                            tint = if (controls.canQueue) ink else inkMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(ComposerToolbarMetrics.ADD_ICON_SIZE_DP.dp)
                        )
                    }
                }
                ComposerMicroTooltipAnchor(
                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SLASH)),
                    paper = true,
                    night = night,
                    palette = palette,
                    clickEnabled = slash.triggerEnabled,
                    onClick = slash.onTriggerSlash,
                    modifier = Modifier
                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                        .semantics { contentDescription = slashDesc }
                        .clip(RoundedCornerShape(7.dp))
                        .then(
                            if (slash.paletteVisible) {
                                Modifier.journalStamp(night = night, tint = stamp, selected = true, cornerRadius = 7.dp)
                            } else {
                                Modifier.journalIconButton(night = night, cornerRadius = 7.dp)
                            }
                        )
                ) { _ ->
                    Text(
                        text = "/",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        lineHeight = 18.sp,
                        color = when {
                            slash.paletteVisible -> stamp
                            !slash.triggerEnabled -> inkMuted.copy(alpha = 0.42f)
                            else -> ink
                        }
                    )
                }
                ComposerMicroTooltipAnchor(
                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.EXPAND_EDITOR)),
                    paper = true,
                    night = night,
                    palette = palette,
                    clickEnabled = true,
                    onClick = { onDraftEditor(true) },
                    modifier = Modifier
                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .journalIconButton(night = night, cornerRadius = 7.dp)
                        .semantics { contentDescription = expandEditorDesc }
                ) { _ ->
                    ComposerExpandIcon(
                        tint = ink,
                        modifier = Modifier.size(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.RIGHT_GROUP_SPACING_DP.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PaperSendModeStrip(
                    controls = controls,
                    selected = sendMode,
                    hasAttachments = state.pendingAttachments.isNotEmpty(),
                    night = night,
                    palette = palette,
                    onSelect = onPickSendMode
                )
                if (showMorphStop) {
                    ComposerMicroTooltipAnchor(
                        tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.STOP_TURN)),
                        paper = true,
                        night = night,
                        palette = palette,
                        clickEnabled = true,
                        onClick = onStop,
                        modifier = Modifier
                            .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(seal)
                            .border(1.dp, seal, RoundedCornerShape(7.dp))
                            .semantics { contentDescription = interruptTurnDesc }
                    ) { _ ->
                        Box(
                            modifier = Modifier
                                .size(ComposerToolbarMetrics.STOP_GLYPH_SIZE_DP.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(JournalPaper.onSeal(night))
                        )
                    }
                } else {
                    ComposerMicroTooltipAnchor(
                        tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SEND_MESSAGE)),
                        paper = true,
                        night = night,
                        palette = palette,
                        clickEnabled = sendEnabled,
                        onClick = {
                            if (slash.handlesSubmit) {
                                slash.submit()
                            } else {
                                onSubmitDraft(inputText, sendMode)
                            }
                        },
                        modifier = Modifier
                            .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sendEnabled) seal else JournalPaper.inset(night))
                            .border(1.dp, if (sendEnabled) seal else rule, RoundedCornerShape(7.dp))
                            .semantics { contentDescription = sendBtnDesc }
                    ) { _ ->
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = null,
                            tint = if (sendEnabled) JournalPaper.onSeal(night) else inkMuted.copy(alpha = 0.45f),
                            modifier = Modifier.size(ComposerToolbarMetrics.SEND_ICON_SIZE_DP.dp)
                        )
                    }
                }
            }
        }
    }
}

internal fun ChatContinuity.submitJournalDraft(
    sessionId: String,
    rawText: String,
    actionKind: WorkbenchModels.SendActionKind,
    onSend: (String, String) -> Boolean,
    onEditTurnAndResend: (String, String) -> Boolean,
    onUpdateDraft: (String) -> Unit,
    onToast: (String) -> Unit,
): Boolean {
    return when (val plan = ComposerBannerLogic.buildSubmitPlan(composerBanner.value, sessionId, rawText, actionKind.wireMode)) {
        is ComposerSubmitPlan.Reject -> {
            onToast(plan.toast)
            false
        }
        is ComposerSubmitPlan.InPlaceEdit -> {
            val sent = onEditTurnAndResend(plan.turnId, plan.text)
            if (sent) {
                onUpdateDraft("")
                composerBanner.value = null
            }
            sent
        }
        is ComposerSubmitPlan.SendMessage -> {
            val sent = onSend(plan.text, plan.wireMode)
            if (sent) composerBanner.value = null
            sent
        }
    }
}
