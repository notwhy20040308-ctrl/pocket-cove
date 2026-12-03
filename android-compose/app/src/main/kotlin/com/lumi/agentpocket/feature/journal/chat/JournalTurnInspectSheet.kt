package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog

@Composable
internal fun JournalInspectedTurn(
    state: ChatProjection,
    session: SessionProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    canInPlaceEdit: Boolean,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode, Boolean) -> Unit,
    onPerformAiStudioTurnAction: (AiStudioTurnAction, Int, String?, (Boolean) -> Unit) -> Unit,
    onEditAiStudioTurn: (Int, PocketModels.TurnNode) -> Unit,
    onDeleteAiStudioTurn: (Int, PocketModels.TurnNode) -> Unit,
    onOpenProcess: (String) -> Unit,
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onPollReceipt: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val night = state.nightMode
    val palette = state.themePalette
    val controls = state.sendControls
    var inspectedTurn by continuity.inspectedTurn
    val isAiStudioSession = session.agent == "aistudio"
    var composerBanner by continuity.composerBanner
    inspectedTurn?.let { node ->
        JournalTurnInspectSheet(
            node = node,
            sessionId = session.id,
            resources = resources,
            isAiStudioSession = isAiStudioSession,
            controls = controls,
            canInPlaceEdit = canInPlaceEdit,
            online = state.connMeta.online,
            writable = session.writable,
            night = night,
            palette = palette,
            onCopy = {
                val qaRecord = parseQuestionAnswerRecord(node)
                val copyText = if (qaRecord != null) {
                    formatQuestionAnswerCopyText(qaRecord, node.fullText)
                } else {
                    node.fullText
                }
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("AgentPocket", copyText))
                onToast(ctx.getString(R.string.chat_toast_copied_full))
            },
            onQuote = { inspectedTurn = null; onQuoteTurn(node) },
            onReEdit = { preferInPlace -> inspectedTurn = null; onReEditTurn(node, preferInPlace) },
            onAiStudioRerun = { remoteIdx ->
                inspectedTurn = null
                onPerformAiStudioTurnAction(AiStudioTurnAction.RERUN, remoteIdx, null) {}
            },
            onAiStudioEdit = { remoteIdx ->
                inspectedTurn = null
                onEditAiStudioTurn(remoteIdx, node)
            },
            onAiStudioDelete = { remoteIdx ->
                inspectedTurn = null
                onDeleteAiStudioTurn(remoteIdx, node)
            },
            onViewProcess = { inspectedTurn = null; onOpenProcess(node.id) },
            onCancelQueued = {
                onPauseAndEditLastInput(node.operationId, node.fullText) { restoredText ->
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
                inspectedTurn = null
            },
            onPollReceipt = { onPollReceipt(node.operationId) },
            onToggleTuck = continuity.messageTucks?.takeIf { node.id.isNotBlank() }?.let { tucks ->
                {
                    val currentlyTucked = tucks[node.id] != ChromeTuckSide.NONE
                    val nextSide = if (currentlyTucked) {
                        ChromeTuckSide.NONE
                    } else {
                        MessageSideTuckHintSpec.defaultTuckSideForRole(node.role)
                    }
                    tucks.set(node.id, nextSide)
                    inspectedTurn = null
                }
            },
            isTucked = continuity.messageTucks?.let { it[node.id] != ChromeTuckSide.NONE } == true,
            onOpenRichMedia = { continuity.openedRichMedia.value = it },
            onOpenExternalLink = { href ->
                val docReq = resolveMarkdownDocRequest(
                    sessionId = session.id,
                    messageId = node.id,
                    messageText = node.fullText,
                    tappedHref = href,
                    documentRefs = node.documentRefs,
                    hasServerDocumentRefs = node.hasServerDocumentRefs
                )
                if (docReq != null) {
                    continuity.openedReaderRequest.value = docReq
                } else if (!isLocalMarkdownHref(href)) {
                    SafeExternalLink.openExternalHttpsLink(ctx, href, onToast)
                }
            },
            onDismiss = { inspectedTurn = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JournalTurnInspectSheet(
    node: PocketModels.TurnNode,
    sessionId: String,
    resources: ChatResources,
    isAiStudioSession: Boolean,
    controls: WorkbenchModels.SendControlMatrix,
    canInPlaceEdit: Boolean,
    online: Boolean,
    writable: Boolean,
    night: Boolean,
    palette: String,
    onCopy: () -> Unit,
    onQuote: () -> Unit,
    onReEdit: (Boolean) -> Unit,
    onAiStudioRerun: (Int) -> Unit,
    onAiStudioEdit: (Int) -> Unit,
    onAiStudioDelete: (Int) -> Unit,
    onViewProcess: () -> Unit,
    onCancelQueued: () -> Unit,
    onPollReceipt: () -> Unit,
    onToggleTuck: (() -> Unit)?,
    isTucked: Boolean,
    onOpenRichMedia: (OpenedRichMediaImage) -> Unit,
    onOpenExternalLink: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)
    val isUser = node.role == "user"
    val qaRecord = remember(node.id, node.kind, node.meta, node.raw) {
        parseQuestionAnswerRecord(node)
    }
    val displayRef = WorkbenchModels.formatDisplayRef(node.reference, node.operationId)
    val turnMeta = remember(node.id, node.meta, node.raw) {
        parseTurnMeta(node.meta ?: node.raw?.optJSONObject("meta"))
    }
    val remoteTurnIndex = turnMeta.turnIndex ?: node.turnIndex
    val canAiStudioTurnActions = isAiStudioSession && writable && online && remoteTurnIndex >= 0 &&
        !WorkbenchModels.isPendingSend(node.status)

    ChatInspectorBottomSheet(onDismissRequest = onDismiss, night = night, palette = palette) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .journalStamp(night = night, tint = if (isUser) seal else stamp, selected = true, cornerRadius = 4.dp)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (isUser) R.string.chat_paper_turn_badge_user else R.string.chat_paper_turn_badge_ai,
                            node.turnIndex + 1
                        ),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isUser) seal else stamp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = buildString {
                        append(DreamColors.statusLabel(node.status))
                        if (displayRef.isNotEmpty()) append(" · ").append(displayRef)
                    },
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkMuted,
                    modifier = Modifier.weight(1f)
                )
                JournalCloseButton(night = night, onClick = onDismiss)
            }

            if (node.status in setOf("queued", "accepted") && controls.canCancelQueued && node.operationId.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalStamp(night = night, tint = JournalPaper.margin(night), selected = false, cornerRadius = 5.dp)
                            .clickable(onClick = onCancelQueued)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.chat_turn_recall_and_edit, displayRef), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = JournalPaper.margin(night))
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalIconButton(night = night, cornerRadius = 5.dp)
                            .clickable(onClick = onPollReceipt)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.chat_turn_check_receipt), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = ink)
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .journalIconButton(night = night, cornerRadius = 5.dp)
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.chat_paper_turn_action_copy), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .journalIconButton(night = night, cornerRadius = 5.dp)
                        .clickable(onClick = onQuote)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.chat_paper_turn_action_quote), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink)
                }
                if (isUser && writable && qaRecord == null && node.fullText.isNotBlank()) {
                    val isPendingSend = node.operationId.isNotEmpty() && WorkbenchModels.isPendingSend(node.status)
                    val willInPlace = !isPendingSend && canInPlaceEdit && online && node.status !in ChatEditBannerState.NOT_SENT_STATUSES
                    val actionLabel = when {
                        isPendingSend -> stringResource(R.string.chat_turn_check_receipt)
                        willInPlace -> stringResource(R.string.chat_paper_turn_action_edit_inplace)
                        else -> stringResource(R.string.chat_turn_action_edit_resend)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalStamp(night = night, tint = seal, selected = false, cornerRadius = 5.dp)
                            .clickable { onReEdit(willInPlace) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = seal)
                    }
                }
                if (node.canViewProcess()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalStamp(night = night, tint = stamp, selected = true, cornerRadius = 5.dp)
                            .clickable(onClick = onViewProcess)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.chat_turn_action_process), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = stamp)
                    }
                }
                if (onToggleTuck != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalIconButton(night = night, cornerRadius = 5.dp)
                            .clickable(onClick = onToggleTuck)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            MessageSideTuckActionIcon(tint = ink, isTucked = isTucked)
                            Text(
                                text = stringResource(if (isTucked) R.string.chat_turn_action_untuck else R.string.chat_turn_action_tuck),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ink
                            )
                        }
                    }
                }
            }

            if (canAiStudioTurnActions) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    if (turnMeta.supports(AiStudioTurnAction.RERUN) || (!isUser && turnMeta.actions.isEmpty())) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .journalStamp(night = night, tint = stamp, selected = true, cornerRadius = 5.dp)
                                .clickable { onAiStudioRerun(remoteTurnIndex) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.chat_turn_action_rerun), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = stamp)
                        }
                    }
                    if (turnMeta.supports(AiStudioTurnAction.EDIT) || turnMeta.actions.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .journalStamp(night = night, tint = seal, selected = false, cornerRadius = 5.dp)
                                .clickable { onAiStudioEdit(remoteTurnIndex) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.chat_turn_action_edit_inplace), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = seal)
                        }
                    }
                    if (turnMeta.supports(AiStudioTurnAction.DELETE) || turnMeta.actions.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .journalStamp(night = night, tint = JournalPaper.margin(night), selected = false, cornerRadius = 5.dp)
                                .clickable { onAiStudioDelete(remoteTurnIndex) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.chat_turn_action_delete), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = JournalPaper.margin(night))
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.8.dp, color = rule)
            if (turnMeta.hasThoughts) {
                ModelThoughtsCard(
                    thoughts = turnMeta.thoughts,
                    streaming = turnMeta.thoughtsStreaming,
                    night = night,
                    palette = palette,
                    defaultExpanded = true
                )
            }
            if (qaRecord != null) {
                SelectionContainer {
                    QuestionAnswerHistoryCard(
                        record = qaRecord,
                        night = night,
                        palette = palette,
                        paper = true,
                        showOuterSurface = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else if (node.fullText.isNotBlank()) {
                SelectionContainer {
                    CompositionLocalProvider(LocalContentColor provides ink) {
                        RichParsedMarkdownBody(
                            text = node.fullText,
                            rules = emptyList(),
                            nightMode = night,
                            palette = palette,
                            accent = stamp,
                            onAccentSurface = false,
                            stableKey = node.id,
                            isStreaming = false,
                            richRefs = node.richRefs,
                            onOpenExternalLink = onOpenExternalLink
                        )
                    }
                }
            }
            val turnRichImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
            if (turnRichImages.isNotEmpty()) {
                RichMediaImageGallery(
                    sessionId = sessionId,
                    messageId = node.id,
                    refs = turnRichImages,
                    resources = resources,
                    nightMode = night,
                    palette = palette,
                    onOpenLightbox = onOpenRichMedia
                )
            }
        }
    }
}

@Composable
internal fun JournalAiStudioTurnDialogs(
    sessionId: String,
    night: Boolean,
    palette: String,
    editingAiStudioTurn: Pair<Int, PocketModels.TurnNode>?,
    onCloseEdit: () -> Unit,
    pendingDeleteAiStudioTurn: Pair<Int, PocketModels.TurnNode>?,
    onCloseDelete: () -> Unit,
    onPerformAiStudioTurnAction: (AiStudioTurnAction, Int, String?, (Boolean) -> Unit) -> Unit,
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    var submittingAiStudioAction by remember(sessionId) { mutableStateOf(false) }
    editingAiStudioTurn?.let { (remoteIdx, turnNode) ->
        AiStudioEditTurnDialog(
            turnIndex = remoteIdx,
            initialText = turnNode.fullText,
            role = turnNode.role,
            submitting = submittingAiStudioAction,
            night = night,
            palette = palette,
            onConfirm = { editedText ->
                submittingAiStudioAction = true
                onPerformAiStudioTurnAction(AiStudioTurnAction.EDIT, remoteIdx, editedText) { ok ->
                    submittingAiStudioAction = false
                    if (ok) onCloseEdit()
                }
            },
            onDismiss = { if (!submittingAiStudioAction) onCloseEdit() }
        )
    }

    pendingDeleteAiStudioTurn?.let { (remoteIdx, turnNode) ->
        val roleLabel = stringResource(if (turnNode.role == "user") R.string.chat_delete_role_user_message else R.string.chat_delete_role_model_reply)
        val preview = PocketModels.truncate(turnNode.fullText.replace('\n', ' '), 60)
        LocalizedAlertDialog(
            onDismissRequest = { onCloseDelete() },
            containerColor = JournalPaper.page(night),
            title = { Text(stringResource(R.string.chat_paper_delete_aistudio_title, remoteIdx + 1), fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = ink) },
            text = {
                Text(
                    text = stringResource(R.string.chat_paper_delete_aistudio_body, roleLabel, preview),
                    fontSize = 13.sp,
                    color = inkMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCloseDelete()
                    onPerformAiStudioTurnAction(AiStudioTurnAction.DELETE, remoteIdx, null) {}
                }) {
                    Text(stringResource(R.string.chat_confirm_delete), color = JournalPaper.margin(night), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { onCloseDelete() }) {
                    Text(stringResource(R.string.common_cancel), color = inkMuted)
                }
            }
        )
    }
}
