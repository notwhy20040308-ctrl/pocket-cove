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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal class TurnInspectorUi(
    val node: PocketModels.TurnNode,
    val displayRef: String,
    val isTucked: Boolean,
    val canTuck: Boolean,
    val canRecall: Boolean,
    val uncertainReceipt: Boolean,
    val failedLocalSend: Boolean = false,
    val dock: List<TurnInspectorAction>,
    val gatewayActions: (@Composable (Boolean) -> Unit)?,
    val remoteActions: Set<RemoteTurnAction>,
    val dispatch: (TurnInspectorAction) -> Unit,
    val checkReceiptAndReturn: () -> Unit,
    val selectRemoteAction: (RemoteTurnAction) -> Unit,
    val dismiss: () -> Unit
) {
    val isUser: Boolean get() = node.role == "user"
}

@Composable
internal fun NativeTurnInspector(
    controller: ChatScreenController,
    resources: ChatResources,
    @Suppress("UNUSED_PARAMETER") paperLayout: Boolean
) {
    val continuity = controller.continuity
    val state = controller.state
    val night = state.nightMode
    val palette = state.themePalette
    val editorialSurface = !LocalUiSkinTokens.current.capabilities.floatingChrome
    val selection = continuity.turnInspectorSelection.value
    val node = selection?.resolve(controller.session.id, state.mapData)
    if (selection != null && node == null) SideEffect {
        if (continuity.turnInspectorSelection.value == selection) continuity.turnInspectorSelection.value = null
    }
    if (selection != null && node != null) key(selection) {
        val context = LocalContext.current
        val latestController by rememberUpdatedState(controller)
        val resolveCurrent = {
            selection.takeIf { continuity.turnInspectorSelection.value == it }
                ?.resolve(latestController.session.id, latestController.state.mapData)
        }
        val dismiss = {
            if (continuity.turnInspectorSelection.value == selection) continuity.turnInspectorSelection.value = null
        }
        val policy = controller.turnPolicy
        val qa = remember(node.id, node.kind, node.meta, node.raw) { parseQuestionAnswerRecord(node) }
        val queryActions = policy.queryGatewayActions(node) && LocalTurnActions.current != null
        var coversEditResend by remember(queryActions, node.id) { mutableStateOf(queryActions && node.role == "user") }
        val gatewayActions: (@Composable (Boolean) -> Unit)? = if (queryActions) {
            { useEditorial ->
                TurnBubbleActionItems(
                    sessionId = controller.session.id,
                    node = node,
                    mapData = state.mapData,
                    paper = useEditorial,
                    refreshKey = state.turnActionRefreshSignal(controller.session),
                    onEditResendCoveredChanged = { coversEditResend = it },
                    dismiss = dismiss
                )
            }
        } else null
        val tucks = continuity.messageTucks?.takeIf { node.id.isNotBlank() }
        val isTucked = tucks?.let { it[node.id] != ChromeTuckSide.NONE } == true
        val remote = policy.remoteTarget(node)
        val disabled = remote?.supported.orEmpty().mapNotNull { action ->
            remote?.let { policy.remoteActionBlock(it, action) }?.let { action to it }
        }
        val pending = controller.pendingRemoteTurns(node)
        val ui = TurnInspectorUi(
            node = node,
            displayRef = WorkbenchModels.formatDisplayRef(node.reference, node.operationId),
            isTucked = isTucked,
            canTuck = tucks != null,
            canRecall = controller.canRecallTurn(node),
            uncertainReceipt = policy.hasUncertainReceipt(node),
            failedLocalSend = policy.isFailedLocalSend(node),
            dock = policy.dockActions(
                node = node,
                hasQuestionAnswer = qa != null,
                hasCopyText = node.fullText.isNotBlank() || qa?.let { it.title.isNotBlank() || it.items.isNotEmpty() } == true,
                gatewayCoversResend = coversEditResend
            ),
            gatewayActions = gatewayActions,
            remoteActions = remote?.supported.orEmpty() - (disabled.map { it.first } + pending.map { it.action }).toSet(),
            dispatch = dispatch@{ action ->
                val currentNode = resolveCurrent() ?: return@dispatch
                when (action) {
                    TurnInspectorAction.COPY -> {
                        val copyText = qa?.let { formatQuestionAnswerCopyText(it, currentNode.fullText) } ?: currentNode.fullText
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText(if (editorialSurface) "AgentPocket" else "turn", copyText))
                        latestController.actions.shell.toast(context.getString(
                            if (editorialSurface) R.string.chat_toast_copied_full else R.string.chat_toast_copied_body
                        ))
                    }
                    TurnInspectorAction.QUOTE -> {
                        dismiss()
                        latestController.orchestrator.startQuote(currentNode)
                    }
                    TurnInspectorAction.PROCESS -> {
                        dismiss()
                        latestController.actions.inspect.openProcess(currentNode.id)
                    }
                    TurnInspectorAction.EDIT_IN_PLACE, TurnInspectorAction.EDIT_AND_RESEND -> {
                        latestController.reEdit(currentNode, preferInPlace = action == TurnInspectorAction.EDIT_IN_PLACE)
                        dismiss()
                    }
                    TurnInspectorAction.CHECK_RECEIPT -> {
                        if (currentNode.operationId.isNotBlank() && WorkbenchModels.isPendingSend(currentNode.status)) {
                            latestController.actions.queue.pollReceipt(currentNode.operationId)
                        }
                    }
                    TurnInspectorAction.RECALL_AND_EDIT -> {
                        if (!latestController.canRecallTurn(currentNode)) return@dispatch
                        latestController.actions.queue.pauseAndEditLastInput(currentNode.operationId, currentNode.fullText) { restoredText ->
                            continuity.composerBanner.value = ComposerBanner(
                                sessionId = latestController.session.id,
                                kind = ComposerBannerKind.RE_EDIT,
                                turn = PocketModels.TurnNode().apply {
                                    role = "user"
                                    fullText = restoredText
                                    status = "cancelled"
                                }
                            )
                        }
                        dismiss()
                    }
                    TurnInspectorAction.DISMISS_UNCERTAIN -> {
                        if (!latestController.turnPolicy.hasUncertainReceipt(currentNode)) return@dispatch
                        latestController.actions.queue.skipPendingOp(currentNode.operationId)
                        dismiss()
                    }
                    TurnInspectorAction.RETRY_FAILED_SEND -> {
                        if (!latestController.turnPolicy.isFailedLocalSend(currentNode)) return@dispatch
                        latestController.actions.queue.retryFailedSend(currentNode.operationId)
                        dismiss()
                    }
                    TurnInspectorAction.DISMISS_FAILED_SEND -> {
                        if (!latestController.turnPolicy.isFailedLocalSend(currentNode)) return@dispatch
                        latestController.actions.queue.dismissFailedSend(currentNode.operationId)
                        dismiss()
                    }
                    TurnInspectorAction.TOGGLE_TUCK -> {
                        val next = if (isTucked) ChromeTuckSide.NONE
                            else MessageSideTuckHintSpec.defaultTuckSideForRole(currentNode.role)
                        tucks?.set(currentNode.id, next)
                        dismiss()
                    }
                }
            },
            checkReceiptAndReturn = {
                val currentNode = resolveCurrent()
                if (currentNode != null && currentNode.operationId.isNotBlank() &&
                    WorkbenchModels.isPendingSend(currentNode.status)
                ) {
                    latestController.reEdit(currentNode)
                    dismiss()
                }
            },
            selectRemoteAction = { action -> resolveCurrent()?.let { latestController.selectRemoteTurnAction(it, action) } },
            dismiss = dismiss
        )
        val scroll = rememberScrollState()
        val skinTokens = rememberUiSkinTokens(night, palette)
        val dock = LocalShellAuxiliaryDock.current
        val body = rememberAuxiliaryContent(docked = dock != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp)
                    .padding(bottom = if (editorialSurface) 26.dp else 28.dp),
                verticalArrangement = if (editorialSurface) Arrangement.spacedBy(10.dp) else Arrangement.Top
            ) {
                UnifiedTurnInspectContent(ui = ui, showClose = dock == null)
                val blockedActions = disabled.map { it.first }.toSet()
                val receipts = (pending + controller.remoteTurnReceipts(node.id).filter { it.action in blockedActions }).distinct()
                RemoteTurnReceiptRow(disabled, receipts, latestController, night, palette)

                TurnInspectorBody(
                    node = node,
                    sessionId = controller.session.id,
                    resources = resources,
                    night = night,
                    palette = palette,
                    skinTokens = skinTokens,
                    qa = qa, renderer = controller.platform.renderer,
                    spacedByLayout = editorialSurface,
                    onImageTap = { continuity.openedAttachment.value = it },
                    onOpenRichMedia = { continuity.openedRichMedia.value = it },
                    onOpenExternalLink = { href ->
                        val document = resolveMarkdownDocRequest(
                            sessionId = controller.session.id,
                            messageId = node.id,
                            messageText = node.fullText,
                            tappedHref = href,
                            documentRefs = node.documentRefs,
                            hasServerDocumentRefs = node.hasServerDocumentRefs
                        )
                        if (document != null) continuity.openedReaderRequest.value = document
                        else if (!isInAppMarkdownHref(href)) controller.openExternalLink(href)
                    },
                    onOpenMarkdownDoc = { docReq ->
                        continuity.openedReaderRequest.value = docReq
                    }
                )
            }
        }
        if (dock != null) {
            dock.Present(ShellAuxiliaryKind.Inspector, dismiss, body)
        } else {
            ChatInspectorBottomSheet(onDismissRequest = dismiss, night = night, palette = palette) { body() }
        }
    }

    controller.panels.remoteTurnConfirmation?.takeIf { it.sessionId == controller.session.id }?.let { confirmation ->
        RemoteTurnConfirmationDialog(controller, confirmation)
    }
}

/** Can be placed in either skin's session menu, even while the current message history is empty. */
@Composable
internal fun NativeRemoteTurnReceiptMenuItems(controller: ChatScreenController, onDismiss: () -> Unit) {
    for (receipt in controller.sessionRemoteTurnReceipts()) {
        DropdownMenuItem(
            text = {
                Column {
                    Text(stringResource(R.string.remote_turn_view_action, stringResource(receipt.action.label)))
                    if (receipt.hasTerminalReceipt) {
                        receipt.receipt?.status?.label?.let {
                            Text(stringResource(it), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (receipt.originalText.isNotBlank()) {
                        Text(PocketModels.truncate(receipt.originalText.replace('\n', ' '), 60),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            onClick = {
                onDismiss()
                controller.openRemoteTurnReceipt(receipt)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteTurnReceiptRow(
    disabled: List<Pair<RemoteTurnAction, RemoteTurnBlock>>,
    receipts: List<RemoteTurnConfirmation>,
    controller: ChatScreenController,
    night: Boolean,
    palette: String
) {
    if (disabled.isEmpty() && receipts.isEmpty()) return
    val tokens = rememberUiSkinTokens(night, palette)
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((action, _) in disabled) {
                TextButton(onClick = {}, enabled = false) { Text(stringResource(action.label)) }
            }
            for (receipt in receipts) {
                TextButton(onClick = { controller.openRemoteTurnReceipt(receipt) }) {
                    Text(stringResource(R.string.remote_turn_view_action, stringResource(receipt.action.label)))
                }
            }
        }
        for (reason in disabled.map { it.second }.distinct()) {
            Text(stringResource(reason.label), color = tokens.colors.inkSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ColumnScope.TurnInspectorBody(
    node: PocketModels.TurnNode,
    sessionId: String,
    resources: ChatResources,
    night: Boolean,
    palette: String,
    skinTokens: UiSkinTokens,
    qa: QuestionAnswerRecord?,
    renderer: PlatformRenderer,
    spacedByLayout: Boolean,
    onImageTap: (SharedAttachment) -> Unit,
    onOpenRichMedia: (OpenedRichMediaImage) -> Unit,
    onOpenExternalLink: (String) -> Unit,
    onOpenMarkdownDoc: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit
) {
    val presentation = rememberStreamMessage(node, renderer).platform
    val accent = skinTokens.colors.accent
    if (node.attachments.isNotEmpty()) {
        if (!spacedByLayout) Spacer(Modifier.height(10.dp))
        node.attachments.forEach { attachment ->
            AttachmentBubbleItem(
                att = attachment,
                resources = resources,
                onImageTap = onImageTap,
                nightMode = night,
                palette = palette,
                onAccentSurface = false
            )
            if (!spacedByLayout) Spacer(Modifier.height(6.dp))
        }
    }
    if (!spacedByLayout) Spacer(Modifier.height(10.dp))
    if (presentation.thoughts.isNotBlank()) {
        ModelThoughtsCard(presentation.thoughts, presentation.thoughtsStreaming, night, palette, defaultExpanded = true)
        if (!spacedByLayout) Spacer(Modifier.height(10.dp))
    }
    if (qa != null) {
        SelectionContainer {
            QuestionAnswerHistoryCard(
                record = qa, night = night, palette = palette, paper = !skinTokens.capabilities.floatingChrome,
                showOuterSurface = false, modifier = Modifier.fillMaxWidth()
            )
        }
    } else if (node.fullText.isNotBlank()) {
        val markdown: @Composable () -> Unit = {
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
                onOpenExternalLink = onOpenExternalLink
            )
        }
        SelectionContainer {
            CompositionLocalProvider(LocalContentColor provides skinTokens.colors.inkPrimary, content = markdown)
        }
    }
    val images = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
    if (images.isNotEmpty()) {
        if (!spacedByLayout) Spacer(Modifier.height(10.dp))
        RichMediaImageGallery(
            sessionId, node.id, images, resources, night, palette, onOpenLightbox = onOpenRichMedia
        )
    }
    if (node.documentRefs.isNotEmpty()) {
        if (!spacedByLayout) Spacer(Modifier.height(10.dp))
        DocumentRefChipsRow(
            sessionId = sessionId,
            messageId = node.id,
            documentRefs = node.documentRefs,
            nightMode = night,
            onAccentSurface = false,
            onOpenMarkdownDoc = onOpenMarkdownDoc,
        )
    }
}

@Composable
private fun RemoteTurnConfirmationDialog(
    controller: ChatScreenController,
    confirmation: RemoteTurnConfirmation
) {
    val night = controller.state.nightMode
    val palette = controller.state.themePalette
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val editing = confirmation.action == RemoteTurnAction.EDIT
    val receipt = confirmation.receipt
    val started = confirmation.request != null
    val terminal = confirmation.hasTerminalReceipt
    val reselectMissing = confirmation.canReselectMissing
    val blocked = if (terminal) null else controller.remoteTurnBlock(confirmation)
    val retry = receipt?.retrySameRequest == true && !confirmation.registered && !reselectMissing
    val conflict = controller.remoteTurnConflict(confirmation)
    val unconfirmed = confirmation.isUnsettled
    val showReselect = !confirmation.busy && (terminal || reselectMissing || !started && blocked != null)
    val reselectBlock = if (showReselect) controller.remoteTurnReselectionBlock(confirmation) else null
    val button = when {
        retry -> R.string.remote_turn_retry_request
        editing -> R.string.remote_turn_save
        confirmation.action == RemoteTurnAction.RERUN -> R.string.remote_turn_confirm_rerun
        else -> R.string.chat_confirm_delete
    }
    val draft by confirmation.draft
    val close = { controller.dismissRemoteTurn(confirmation) }
    val dialogBg = if (skinTokens.capabilities.floatingChrome) {
        skinTokens.colors.modalBg.copy(alpha = if (night) 0.92f else 0.88f)
    } else {
        skinTokens.colors.canvasBg
    }
    LocalizedAlertDialog(
        onDismissRequest = close,
        containerColor = dialogBg,
        titleContentColor = tokens.colors.inkPrimary,
        textContentColor = tokens.colors.inkPrimary,
        shape = tokens.shapes.dialog,
        title = {
            Text(stringResource(confirmation.action.label), fontFamily = tokens.typography.titleFont)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (editing) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { confirmation.draft.value = it },
                        enabled = !started && !confirmation.busy,
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (confirmation.action == RemoteTurnAction.DELETE) {
                    Text(stringResource(R.string.remote_turn_delete_body,
                        PocketModels.truncate(confirmation.originalText.replace('\n', ' '), 60)))
                }
                if (confirmation.receiptCheck != RemoteTurnReceiptCheck.NOT_FOUND) {
                    receipt?.status?.let { Text(stringResource(it.label), color = tokens.colors.inkSecondary) }
                }
                receipt?.failureLabel?.let { Text(stringResource(it), color = tokens.colors.inkSecondary) }
                if (blocked != null && blocked != reselectBlock) Text(stringResource(blocked.label), color = tokens.colors.inkSecondary)
                if (reselectBlock != null) Text(stringResource(reselectBlock.label), color = tokens.colors.inkSecondary)
                confirmation.receiptCheck?.let { Text(stringResource(it.label), color = tokens.colors.inkSecondary) }
                if (unconfirmed && !confirmation.policy.canReadReceipt) {
                    Text(stringResource(R.string.remote_turn_receipt_unavailable), color = tokens.colors.inkSecondary)
                }
                confirmation.request?.let { request ->
                    SelectionContainer {
                        Text(stringResource(R.string.remote_turn_operation_id, request.operationId), color = tokens.colors.inkSecondary)
                    }
                }
                if (confirmation.busy) CircularProgressIndicator(Modifier.size(20.dp), color = tokens.colors.accent)
            }
        },
        confirmButton = {
            if (conflict != null) {
                TextButton(onClick = { controller.openRemoteTurnReceipt(conflict) }) {
                    Text(stringResource(R.string.remote_turn_view_action, stringResource(conflict.action.label)))
                }
            } else if (terminal && !(confirmation.canCheckUnsent && confirmation.policy.canReadReceipt)) {
                TextButton(onClick = { controller.acknowledgeRemoteTurn(confirmation) }, enabled = !confirmation.busy) {
                    Text(stringResource(R.string.remote_turn_acknowledge))
                }
            } else if ((!started && (confirmation.action != RemoteTurnAction.RERUN ||
                    confirmation.requiresRerunConfirmation)) || retry
            ) {
                TextButton(
                    onClick = { controller.confirmRemoteTurn(confirmation, draft.takeIf { editing }) },
                    enabled = controller.canConfirm(confirmation) &&
                        (!editing || draft.isNotBlank() && draft != confirmation.originalText)
                ) { Text(stringResource(button)) }
            } else if (confirmation.policy.canReadReceipt && started && (!terminal || confirmation.canCheckUnsent)) {
                TextButton(onClick = { controller.readRemoteTurnReceipt(confirmation) }, enabled = controller.canReadRemoteTurn(confirmation)) {
                    Text(stringResource(R.string.remote_turn_check_receipt))
                }
            }
        },
        dismissButton = {
            Row {
                if (retry && confirmation.policy.canReadReceipt) {
                    TextButton(onClick = { controller.readRemoteTurnReceipt(confirmation) }, enabled = controller.canReadRemoteTurn(confirmation)) {
                        Text(stringResource(R.string.remote_turn_check_receipt))
                    }
                }
                if (showReselect) {
                    TextButton(
                        onClick = { controller.reselectRemoteTurn(confirmation) },
                        enabled = reselectBlock == null
                    ) {
                        Text(stringResource(R.string.remote_turn_reselect))
                    }
                }
                TextButton(onClick = close) {
                    Text(stringResource(if (started) R.string.remote_turn_close else R.string.common_cancel))
                }
            }
        }
    )
}

private val RemoteTurnStatus.label: Int
    get() = when (this) {
        RemoteTurnStatus.ACCEPTED -> R.string.remote_turn_accepted
        RemoteTurnStatus.MISSING -> R.string.remote_turn_receipt_not_found
        RemoteTurnStatus.QUEUED -> R.string.remote_turn_queued
        RemoteTurnStatus.APPLIED -> R.string.remote_turn_applied
        RemoteTurnStatus.COMPLETED -> R.string.remote_turn_completed
        RemoteTurnStatus.FAILED -> R.string.remote_turn_failed
        RemoteTurnStatus.UNKNOWN -> R.string.remote_turn_unknown
        RemoteTurnStatus.BLOCKED -> R.string.remote_turn_not_sent
    }

@Composable
internal fun turnInspectorDockItems(
    ui: TurnInspectorUi,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    ink: Color,
    processTint: Color,
    editTint: Color
): List<TurnDockItem> {
    val editorialSurface = !LocalUiSkinTokens.current.capabilities.floatingChrome
    return ui.dock.map { action ->
        val select = if (action == TurnInspectorAction.CHECK_RECEIPT) ui.checkReceiptAndReturn else { { ui.dispatch(action) } }
        when (action) {
            TurnInspectorAction.COPY -> TurnDockItem(
                stringResource(
                    if (editorialSurface) R.string.chat_paper_turn_action_copy
                    else R.string.chat_turn_action_copy_body
                ),
                ink, { TurnCopyIcon(it) }, select
            )
            TurnInspectorAction.QUOTE -> TurnDockItem(
                stringResource(
                    if (editorialSurface) R.string.chat_paper_turn_action_quote
                    else R.string.chat_turn_action_quote
                ),
                ink, { TurnQuoteIcon(it) }, select
            )
            TurnInspectorAction.PROCESS -> TurnDockItem(
                stringResource(R.string.chat_turn_action_process), processTint, { TurnProcessIcon(it) }, select
            )
            TurnInspectorAction.CHECK_RECEIPT, TurnInspectorAction.EDIT_IN_PLACE, TurnInspectorAction.EDIT_AND_RESEND -> {
                val label = when (action) {
                    TurnInspectorAction.CHECK_RECEIPT -> R.string.chat_turn_check_receipt
                    TurnInspectorAction.EDIT_IN_PLACE -> if (editorialSurface) {
                        R.string.chat_paper_turn_action_edit_inplace
                    } else {
                        R.string.chat_turn_action_edit_and_rerun
                    }
                    else -> R.string.chat_turn_action_edit_resend
                }
                TurnDockItem(stringResource(label), editTint, { TurnEditIcon(it) }, select)
            }
            else -> error("Action ${action.name} is outside the inspector dock")
        }
    }
}
