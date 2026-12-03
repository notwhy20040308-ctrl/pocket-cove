package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ArchipelagoTurnSheet(
    state: ChatProjection,
    resources: ChatResources,
    continuity: ChatContinuity,
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onSkipPendingOp: (String) -> Unit,
    onPerformAiStudioTurnAction: (AiStudioTurnAction, Int, String?, (Boolean) -> Unit) -> Unit,
    onPollReceipt: (String) -> Unit,
    onOpenProcess: (String) -> Unit,
    onToast: (String) -> Unit,
    session: SessionProjection,
    canInPlaceEdit: Boolean,
    onEditAiStudioTurn: (Pair<Int, PocketModels.TurnNode>) -> Unit,
    onDeleteAiStudioTurn: (Pair<Int, PocketModels.TurnNode>) -> Unit,
    startReEdit: (PocketModels.TurnNode) -> Unit,
    startQuote: (PocketModels.TurnNode) -> Unit,
) {
    val ctx = LocalContext.current
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = DreamColors.inkPrimary(night, palette)
    val accent = DreamColors.themeAccent(palette, night)
    val controls = state.sendControls
    var inspectedTurn by continuity.inspectedTurn
    val isAiStudioSession = session.agent == "aistudio"
    var composerBanner by continuity.composerBanner
    var openedAttachment by continuity.openedAttachment

    inspectedTurn?.let { node ->
        ChatInspectorBottomSheet(
            onDismissRequest = { inspectedTurn = null },
            night = night,
            palette = palette
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val isUser = node.role == "user"
                    Surface(
                        color = (if (isUser) DreamColors.BubbleHues[2] else accent).copy(alpha = 0.16f),
                        shape = ContinuousCapsule
                    ) {
                        Text(
                            text = stringResource(
                                if (isUser) R.string.chat_turn_badge_user else R.string.chat_turn_badge_ai,
                                node.turnIndex + 1
                            ),
                            color = if (isUser) DreamColors.BubbleHues[2] else accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    val displayRef = WorkbenchModels.formatDisplayRef(node.reference, node.operationId)
                    Text(
                        text = buildString {
                            append(DreamColors.statusLabel(node.status))
                            if (displayRef.isNotEmpty()) append(" · ").append(displayRef)
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    SheetCloseButton(night = night, inkMain = inkMain, onClick = { inspectedTurn = null })
                }

                if (node.status in setOf("queued", "accepted") && controls.canCancelQueued && node.operationId.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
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
                            shape = ContinuousCapsule,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.chat_turn_recall_and_edit, WorkbenchModels.formatDisplayRef(node.reference, node.operationId)), fontSize = 12.sp, color = DreamColors.Danger)
                        }
                        TextButton(onClick = { onPollReceipt(node.operationId) }) {
                            Text(stringResource(R.string.chat_turn_check_receipt), fontSize = 12.sp)
                        }
                    }
                }

                // Unified Bubble Action Bar (Copy / Re-Edit / Quote / Process / AI Studio Turn Actions revealed cleanly on tap)
                val qaRecord = remember(node.id, node.kind, node.meta, node.raw) {
                    parseQuestionAnswerRecord(node)
                }
                val hasCopyText = node.fullText.isNotBlank() || qaRecord?.let {
                    it.items.isNotEmpty() || it.title.isNotBlank()
                } == true
                val turnMeta = remember(node.id, node.meta, node.raw) {
                    parseTurnMeta(node.meta ?: node.raw?.optJSONObject("meta"))
                }
                val remoteTurnIndex = turnMeta.turnIndex ?: node.turnIndex
                val canAiStudioTurnActions = isAiStudioSession && session.writable && state.connMeta.online &&
                    remoteTurnIndex >= 0 && !WorkbenchModels.isPendingSend(node.status)
                val canViewProcess = node.canViewProcess()
                val activeTucks = continuity.messageTucks
                val canTuckTurn = activeTucks != null && node.id.isNotBlank()
                if (hasCopyText || canViewProcess || canAiStudioTurnActions || canTuckTurn) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (canAiStudioTurnActions) {
                            if (turnMeta.supports(AiStudioTurnAction.RERUN) || (node.role != "user" && turnMeta.actions.isEmpty())) {
                                FilledTonalButton(
                                    onClick = {
                                        inspectedTurn = null
                                        onPerformAiStudioTurnAction(AiStudioTurnAction.RERUN, remoteTurnIndex, null) {}
                                    },
                                    shape = ContinuousCapsule,
                                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                                ) {
                                    Text(stringResource(R.string.chat_turn_action_rerun), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accent)
                                }
                            }
                            if (turnMeta.supports(AiStudioTurnAction.EDIT) || turnMeta.actions.isEmpty()) {
                                FilledTonalButton(
                                    onClick = {
                                        inspectedTurn = null
                                        onEditAiStudioTurn(remoteTurnIndex to node)
                                    },
                                    shape = ContinuousCapsule,
                                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                                ) {
                                    Text(stringResource(R.string.chat_turn_action_edit_inplace), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            if (turnMeta.supports(AiStudioTurnAction.DELETE) || turnMeta.actions.isEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        inspectedTurn = null
                                        onDeleteAiStudioTurn(remoteTurnIndex to node)
                                    },
                                    shape = ContinuousCapsule,
                                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                                ) {
                                    Text(stringResource(R.string.chat_turn_action_delete), fontSize = 12.sp, color = DreamColors.Danger, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (hasCopyText) {
                            val copiedToast = stringResource(R.string.chat_toast_copied_body)
                            FilledTonalButton(
                                onClick = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val copyText = qaRecord?.let { formatQuestionAnswerCopyText(it, node.fullText) } ?: node.fullText
                                    cm?.setPrimaryClip(ClipData.newPlainText("turn", copyText))
                                    onToast(copiedToast)
                                },
                                shape = ContinuousCapsule,
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.chat_turn_action_copy_body), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (qaRecord == null && session.writable && node.fullText.isNotBlank() && node.role == "user") {
                            val isPendingSend = node.operationId.isNotEmpty() && WorkbenchModels.isPendingSend(node.status)
                            val willInPlace = !isPendingSend && canInPlaceEdit && node.status !in ChatEditBannerState.NOT_SENT_STATUSES
                            FilledTonalButton(
                                onClick = {
                                    startReEdit(node)
                                    inspectedTurn = null
                                },
                                shape = ContinuousCapsule,
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                            ) {
                                val label = when {
                                    isPendingSend -> stringResource(R.string.chat_turn_check_receipt)
                                    willInPlace -> stringResource(R.string.chat_turn_action_edit_and_rerun)
                                    else -> stringResource(R.string.chat_turn_action_edit_resend)
                                }
                                Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (session.writable && hasCopyText) {
                            OutlinedButton(
                                onClick = {
                                    startQuote(node)
                                    inspectedTurn = null
                                },
                                shape = ContinuousCapsule,
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.chat_turn_action_quote), fontSize = 12.sp)
                            }
                        }
                        if (canViewProcess) {
                            OutlinedButton(
                                onClick = {
                                    inspectedTurn = null
                                    onOpenProcess(node.id)
                                },
                                shape = ContinuousCapsule,
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.chat_turn_action_process), fontSize = 12.sp, color = accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (activeTucks != null && node.id.isNotBlank()) {
                            val isTucked = activeTucks[node.id] != ChromeTuckSide.NONE
                            OutlinedButton(
                                onClick = {
                                    val nextSide = if (isTucked) {
                                        ChromeTuckSide.NONE
                                    } else {
                                        MessageSideTuckHintSpec.defaultTuckSideForRole(node.role)
                                    }
                                    activeTucks.set(node.id, nextSide)
                                    inspectedTurn = null
                                },
                                shape = ContinuousCapsule,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    MessageSideTuckActionIcon(tint = inkMain, isTucked = isTucked)
                                    Text(
                                        text = stringResource(if (isTucked) R.string.chat_turn_action_untuck else R.string.chat_turn_action_tuck),
                                        fontSize = 12.sp,
                                        color = inkMain,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                if (node.status == "uncertain" && node.operationId.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(color = DreamColors.Warn.copy(alpha = 0.14f), shape = ContinuousRoundedRectangle(16.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.chat_turn_uncertain_notice), fontSize = 12.5.sp, color = DreamColors.Warn, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onPollReceipt(node.operationId) }) {
                                    Text(stringResource(R.string.chat_turn_query_receipt))
                                }
                                OutlinedButton(onClick = {
                                    onSkipPendingOp(node.operationId)
                                    inspectedTurn = null
                                }) {
                                    Text(stringResource(R.string.chat_turn_dismiss_uncertain))
                                }
                            }
                        }
                    }
                }

                if (node.attachments.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    node.attachments.forEach { att ->
                        AttachmentBubbleItem(
                            att = att,
                            resources = resources,
                            onImageTap = { openedAttachment = it },
                            nightMode = night,
                            palette = palette,
                            onAccentSurface = false,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }

                Spacer(Modifier.height(10.dp))
                if (turnMeta.hasThoughts) {
                    ModelThoughtsCard(
                        thoughts = turnMeta.thoughts,
                        streaming = turnMeta.thoughtsStreaming,
                        night = night,
                        palette = palette,
                        defaultExpanded = true
                    )
                    Spacer(Modifier.height(10.dp))
                }
                if (qaRecord != null) {
                    SelectionContainer {
                        QuestionAnswerHistoryCard(
                            record = qaRecord,
                            night = night,
                            palette = palette,
                            paper = false,
                            showOuterSurface = false,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (node.fullText.isNotBlank()) {
                    SelectionContainer {
                        RichParsedMarkdownBody(
                            text = node.fullText,
                            rules = emptyList(),
                            nightMode = night,
                            palette = palette,
                            accent = accent,
                            onAccentSurface = false,
                            stableKey = node.id,
                            isStreaming = false,
                            richRefs = node.richRefs,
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
                            }
                        )
                    }
                }
                val turnRichImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
                if (turnRichImages.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    RichMediaImageGallery(
                        sessionId = session.id,
                        messageId = node.id,
                        refs = turnRichImages,
                        resources = resources,
                        nightMode = night,
                        palette = palette,
                        onOpenLightbox = { continuity.openedRichMedia.value = it }
                    )
                }
            }
        }
    }
}
