package com.lumi.agentpocket

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.TextFieldValue

/** Session-scoped view memory. Draft text, operation receipts and SSE remain controller-owned. */
internal class ChatContinuity(operations: SessionTurnOperations = SessionTurnOperations()) {
    val chatPanels = ChatPanelState(operations.native)
    val turnActionConfirmation = operations.gateway
    val userPickedSendMode = mutableStateOf(false)
    val turnInspectorSelection = mutableStateOf<TurnInspectorSelection?>(null)
    val processTurn = mutableStateOf<String?>(null)
    val showRenameDialog = mutableStateOf(false)
    val showAttachSheet = mutableStateOf(false)
    val showLongEditor = mutableStateOf(false)
    val showOutlineSheet = mutableStateOf(false)
    val showModelSettingsSheet = mutableStateOf(false)
    val showQuickModelSheet = mutableStateOf(false)
    val showHeaderMenu = mutableStateOf(false)
    val showSubagentsSheet = mutableStateOf(false)
    val showRunProgressSheet = mutableStateOf(false)
    val showGoalInspectorSheet = mutableStateOf(false)
    val showScheduledTasksSheet = mutableStateOf(false)
    val showSessionDocsSheet = mutableStateOf(false)
    val goalCardExpandNonce = mutableIntStateOf(0)
    val showChatSearchBar = mutableStateOf(false)
    val chatSearchQuery = mutableStateOf("")
    val chatSearchAppliedQuery = mutableStateOf<String?>(null)
    val chatSearchMatchId = mutableStateOf<String?>(null)
    val chatSearchLocatingId = mutableStateOf<String?>(null)
    val chatSearchPendingJumpId = mutableStateOf<String?>(null)
    val outlineQuery = mutableStateOf("")
    val composerBanner = mutableStateOf<ComposerBanner?>(null)
    val openedAttachment = mutableStateOf<SharedAttachment?>(null)
    val openedRichMedia = mutableStateOf<OpenedRichMediaImage?>(null)
    val openedReaderRequest = mutableStateOf<ReaderSheetRequest?>(null)
    val pendingAutoFocusComposer = mutableStateOf(false)
    val showStarredDocsSheet = mutableStateOf(false)
    val showDeviceSendSheet = mutableStateOf(false)
    val ideaPanelRequested = mutableStateOf(false)
    val edgeArcActive = mutableStateOf(false)
    val edgeArcStage = mutableStateOf(EdgeArcStage.RESTING)
    val composerFocused = mutableStateOf(false)
    val quickCaptureActive = mutableStateOf(false)
    val quickCaptureFocused = mutableStateOf(false)
    val composerFocus = androidx.compose.ui.focus.FocusRequester()
    private var editor by mutableStateOf(TextFieldValue())
    private var editorRevision = -1L
    private var selectionBeforeMenu: Pair<WorkbenchModels.SessionDraft, TextFieldValue>? = null

    fun captureMenuSelection(draft: WorkbenchModels.SessionDraft) {
        selectionBeforeMenu = editorValue(draft).takeUnless { it.selection.collapsed }?.let { draft to it }
    }

    fun restoreMenuSelection(draft: WorkbenchModels.SessionDraft) {
        val saved = selectionBeforeMenu
        selectionBeforeMenu = null
        if (saved != null && saved.first == draft && editorValue(draft).text == saved.second.text) {
            editor = editorValue(draft).copy(selection = saved.second.selection)
        }
    }

    var reading: ReadingAnchor? = null
    var captureReading: (() -> ReadingAnchor?)? = null
    var jumpToMessage: ((String?) -> Unit)? = null
    var submitComposerDraft: (() -> Boolean)? = null
    var isSlashMenuOpen: (() -> Boolean)? = null
    var messageTucks: MessageTucks? = null
    var seenSendNonce: Long? = null

    fun capture() { captureReading?.invoke()?.let { reading = it } }

    fun captureOutlinePosition(): String? {
        capture()
        return reading?.messageId
    }

    fun restore(snapshot: ThemeHandoff, liveSessionId: String?, liveDraft: WorkbenchModels.SessionDraft) {
        if (snapshot.route.sessionId != liveSessionId) return
        reading = snapshot.reading
        processTurn.value = snapshot.route.processId
        if (snapshot.draft == liveDraft) {
            editor = editorValue(liveDraft).copy(selection = snapshot.selection)
        }
    }

    fun editorValue(draft: WorkbenchModels.SessionDraft): TextFieldValue =
        if (draft.revision < editorRevision || editor.text == draft.text) editor
        else editor.copy(
            text = draft.text,
            selection = androidx.compose.ui.text.TextRange(draft.text.length),
            composition = null
        )

    fun edit(value: TextFieldValue, draft: WorkbenchModels.SessionDraft, changeDraft: (String) -> Unit) {
        val textChanged = value.text != editorValue(draft).text
        editorRevision = maxOf(editorRevision, draft.revision) + if (textChanged) 1 else 0
        editor = value
        if (textChanged) changeDraft(value.text)
    }
}

internal data class ParagraphKey(val text: String, val occurrence: Int, val sourceOffset: Int = -1)
internal data class ReadingAnchor(
    val messageId: String,
    val order: List<String>,
    val paragraph: ParagraphKey?,
    val paragraphOffset: Int,
    val messageOffset: Int,
    val following: Boolean
) {
    // Both lists are newest first, just like the chat LazyColumn.
    fun resolveMessage(available: List<String>): Int {
        if (following || available.isEmpty()) return 0
        available.indexOf(messageId).takeIf { it >= 0 }?.let { return it }
        val from = order.indexOf(messageId)
        val indices = available.withIndex().associate { it.value to it.index }
        for (distance in 1..order.size) {
            indices[order.getOrNull(from + distance)]?.let { return it }
            indices[order.getOrNull(from - distance)]?.let { return it }
        }
        return from.coerceIn(0, available.lastIndex)
    }

    fun messageScrollOffset(resolved: String?) =
        if (!following && resolved == messageId && paragraph == null) messageOffset else 0

    fun paragraphShift(resolved: String?, positions: Map<ParagraphKey, Float>, edge: Float): Float? {
        if (following || resolved != messageId) return null
        val saved = paragraph ?: return null
        val top = positions[saved]
            ?: positions.entries.firstOrNull { (key, _) ->
                // SSE may extend the captured paragraph without changing where it begins.
                saved.sourceOffset >= 0 && key.sourceOffset == saved.sourceOffset &&
                    key.text.startsWith(saved.text)
            }?.value
            ?: positions.entries.firstOrNull { (key, _) ->
                key.text == saved.text && key.occurrence == saved.occurrence
            }?.value
            ?: return null
        return edge - paragraphOffset - top
    }
}
