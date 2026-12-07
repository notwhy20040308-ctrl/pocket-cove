package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.SessionSendController.Companion.validateMessageLengthError
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal class SessionComposerEdits(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    private val directory: WorkbenchDirectoryController,
    private val showToast: (String) -> Unit,
    private val drafts: SessionSendDrafts,
) {
    private val composerEdits = ConcurrentHashMap<ComposerSessionIdentity, ComposerEditAttempt>()
    private val composerReceiptReads = ConcurrentHashMap.newKeySet<String>()

    fun checkPendingReceipt(session: PocketModels.SessionItem, text: String): Boolean {
        val pending = composerEdits[ComposerSessionIdentity.from(session)] ?: return false
        if (pending.text != text || state.value.pendingAttachments.isNotEmpty()) return false
        checkComposerEditReceipt(pending)
        return true
    }

    fun editTurnAndResend(messageId: String, rawText: String): Boolean {
        val initial = state.value
        val selection = ComposerTurnEditSelection.capture(initial, messageId, directory.currentConnectionGeneration()) ?: return false
        val sid = selection.sessionId
        if (sid in initial.sendingOperations || initial.pendingAttachments.isNotEmpty()) return false
        composerEdits[selection.identity]?.let {
            checkComposerEditReceipt(it)
            return false
        }
        val text = rawText.trim()
        validateMessageLengthError(text)?.let {
            showToast(it)
            return false
        }
        val currentDraft = drafts.latestDraft(sid)
        if (text.isBlank() || currentDraft.pendingOperationId != null) return false

        val opId = UUID.randomUUID().toString()
        if (!state.compareAndSet(initial, initial.copy(sendingOperations = initial.sendingOperations + (sid to opId)))) return false
        val edit = ComposerEditAttempt(selection, opId, text, ComposerEditDraft(currentDraft, sid, text))
        val observer = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            state.collect { selection.observe(it, opId, directory.currentConnectionGeneration()) }
        }
        // The caller clears its accepted banner and draft in the same UI event.
        // Deliver any recovery on Main after that event, including a failed first read.
        val job = scope.launch(Dispatchers.Main) { runComposerEdit(edit) }
        job.invokeOnCompletion {
            observer.cancel()
            state.update {
                if (it.sendingOperations[sid] == opId) it.copy(sendingOperations = it.sendingOperations - sid)
                else it
            }
        }
        return true
    }

    private suspend fun runComposerEdit(edit: ComposerEditAttempt) {
        val sid = edit.selection.sessionId
        val client = TurnActionClient(appContext, store)
        var failure: String? = null
        try {
            val result = withContext(Dispatchers.IO) {
                val current = { edit.selection.observe(state.value, edit.operationId, directory.currentConnectionGeneration()) }
                val owner = coroutineContext
                val confirmation = client.prepareAppendEdit(
                    sid, edit.selection.anchor, edit.selection.source, edit.selection.selectedUnder,
                    edit.operationId, edit.text, edit.selection.originalText, current
                ) ?: return@withContext null
                edit.confirmation = confirmation
                client.submitConfirmed(confirmation, current) { owner.isActive && current() != null }
            }
            if (result != null && settleComposerEdit(edit, result)) return
        } catch (e: CancellationException) {
            throw e
        } catch (_: PocketHttp.WriteNotAuthorized) {
            failure = appContext.getString(R.string.remote_turn_expired)
        } catch (_: TurnActionContractUnavailable) {
            failure = appContext.getString(R.string.turn_actions_native_gateway_required)
        } catch (e: TurnActionEditUnavailable) {
            failure = e.message ?: appContext.getString(R.string.turn_actions_target_not_found)
        } catch (e: Exception) {
            failure = PocketErrorHumanizer.format(e, context = appContext)
        }
        restoreComposerDraft(edit)
        val confirmation = edit.confirmation
        if (confirmation?.hasAttempt == true) {
            confirmation.expireForChangedSource()
            composerEdits[edit.selection.identity] = edit
            checkComposerEditReceipt(edit)
        } else if (edit.selection.isSameSession(state.value)) {
            showToast(failure ?: appContext.getString(R.string.remote_turn_expired))
        }
    }

    private fun checkComposerEditReceipt(edit: ComposerEditAttempt) {
        val confirmation = edit.confirmation ?: return
        if (!composerReceiptReads.add(edit.operationId)) return
        val job = scope.launch(Dispatchers.Main) {
            try {
                if (state.value.connMeta.online && !state.value.offlineDemoMode) {
                    val checked = withContext(Dispatchers.IO) {
                        TurnActionClient(appContext, store).lookupReceipt(confirmation)
                    }
                    if (settleComposerEdit(edit, checked)) return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Until a receipt can be verified, keep the original operation and draft.
            }
            if (edit.selection.isSameSession(state.value)) {
                val id = appContext.getString(R.string.turn_actions_operation_reference, edit.operationId)
                showToast("${appContext.getString(R.string.turn_actions_receipt_unknown)}\n$id")
            }
        }
        job.invokeOnCompletion { composerReceiptReads.remove(edit.operationId) }
    }

    private fun settleComposerEdit(edit: ComposerEditAttempt, receipt: TurnActionReceipt): Boolean {
        val confirmation = edit.confirmation ?: return false
        val sid = edit.selection.sessionId
        confirmation.recordReceipt(receipt)
        val observed = confirmation.receipt ?: return false
        when (observed.state) {
            TurnActionReceiptState.REJECTED -> {
                restoreComposerDraft(edit)
                if (edit.selection.isSameSession(state.value)) {
                    showToast(observed.reason ?: appContext.getString(R.string.turn_actions_receipt_rejected))
                }
            }
            TurnActionReceiptState.ACCEPTED, TurnActionReceiptState.EXECUTING, TurnActionReceiptState.COMPLETED -> {
                currentComposerDraft(edit)?.let(edit.draft::clearRestored)?.let(drafts::persistDraft)
                if (edit.selection.isSameSession(state.value)) history.fetchSessionMapAndLatest(sid)
            }
            TurnActionReceiptState.MISSING -> {
                if (!confirmation.canReselectAfterMissing) return false
                restoreComposerDraft(edit)
                if (edit.selection.isSameSession(state.value)) {
                    showToast(appContext.getString(R.string.turn_actions_receipt_missing))
                }
            }
            TurnActionReceiptState.UNKNOWN -> return false
        }
        composerEdits.remove(edit.selection.identity, edit)
        return true
    }

    private fun currentComposerDraft(edit: ComposerEditAttempt): WorkbenchModels.SessionDraft? {
        val live = state.value
        val sid = edit.selection.sessionId
        if (live.activeSession?.id == sid && !edit.selection.isSameSession(live)) return null
        return drafts.latestDraft(sid)
    }

    private fun restoreComposerDraft(edit: ComposerEditAttempt) {
        currentComposerDraft(edit)?.let(edit.draft::restore)?.let(drafts::persistDraft)
    }
}

private class ComposerEditAttempt(
    val selection: ComposerTurnEditSelection,
    val operationId: String,
    val text: String,
    val draft: ComposerEditDraft
) {
    var confirmation: TurnActionConfirmation? = null
}

internal class ComposerTurnEditSelection private constructor(
    val identity: ComposerSessionIdentity,
    val source: TurnActionSource,
    val anchor: TurnActionAnchor,
    val selectedUnder: TurnActionRefreshSignal,
    private val connectionGeneration: Long,
    val originalText: String,
    private val originalOperationId: String,
    private val originalStatus: String
) {
    private val expired = AtomicBoolean(false)
    val sessionId: String get() = identity.sessionId

    fun isSameSession(live: AgentPocketUiState): Boolean =
        live.activeSession?.let(ComposerSessionIdentity::from) == identity

    fun observe(live: AgentPocketUiState, operationId: String, generation: Long): TurnActionRefreshSignal? {
        if (expired.get()) return null
        val current = if (generation == connectionGeneration) refresh(live, operationId) else null
        if (current == null) expired.set(true)
        return current.takeUnless { expired.get() }
    }

    private fun refresh(live: AgentPocketUiState, operationId: String): TurnActionRefreshSignal? {
        if (!isSameSession(live) || live.sendingOperations[sessionId] != operationId ||
            live.pendingAttachments.isNotEmpty() ||
            !source.matches(sessionId, anchor, live.mapData)
        ) return null
        val row = live.mapData.turns.singleOrNull { it.id == source.messageId } ?: return null
        if (row.fullText.orEmpty() != originalText || row.operationId.orEmpty() != originalOperationId ||
            row.status.orEmpty() != originalStatus
        ) return null
        val projection = live.chatProjection()
        val session = projection.activeSession ?: return null
        return projection.turnActionRefreshSignal(session).takeIf { it == selectedUnder }
    }

    companion object {
        fun capture(state: AgentPocketUiState, messageId: String, generation: Long): ComposerTurnEditSelection? {
            val session = state.activeSession ?: return null
            if (!session.writable || state.offlineDemoMode || !state.connMeta.online ||
                !SessionCapabilities.supportsEditAndResend(session.capabilities) || session.chatIsSpecialized()
            ) return null
            val row = state.mapData.turns.singleOrNull { it.id == messageId && it.role == "user" } ?: return null
            if (row.status in ChatEditBannerState.NOT_SENT_STATUSES) return null
            val target = resolveTurnActionTarget(session.id, row, state.mapData) as? TurnActionTargetResolution.Resolved
                ?: return null
            val projection = state.chatProjection()
            val selectedUnder = projection.turnActionRefreshSignal(projection.activeSession ?: return null)
            return ComposerTurnEditSelection(
                ComposerSessionIdentity.from(session), TurnActionSource(messageId, "user"), target.anchor, selectedUnder, generation,
                row.fullText.orEmpty(), row.operationId.orEmpty(), row.status.orEmpty()
            )
        }

        private fun PocketModels.SessionItem.chatIsSpecialized(): Boolean =
            ChatPlatformRegistry.Native.resolve(agent).remoteTurns != null
    }
}

internal data class ComposerSessionIdentity(
    val sessionId: String, val agent: String, val nativeId: String, val accountRef: String, val nodeId: String
) {
    companion object {
        fun from(session: PocketModels.SessionItem) = ComposerSessionIdentity(
            session.id.orEmpty(), session.agent.orEmpty(), session.nativeId.orEmpty(),
            session.accountRef.orEmpty(), session.nodeId.orEmpty()
        )
    }
}

internal class ComposerEditDraft(submitted: WorkbenchModels.SessionDraft, private val sessionId: String, private val text: String) {
    private val clearedRevision = submitted.revision + if (submitted.sessionId == sessionId && submitted.text.isEmpty()) 0 else 1
    private var restoredRevision: Long? = null

    fun restore(current: WorkbenchModels.SessionDraft): WorkbenchModels.SessionDraft? {
        if (current.sessionId != sessionId || current.revision != clearedRevision ||
            current.text.isNotEmpty() || current.pendingOperationId != null
        ) return null
        return current.copy(text = text, revision = current.revision + 1, updatedAtMs = System.currentTimeMillis())
            .also { restoredRevision = it.revision }
    }

    fun clearRestored(current: WorkbenchModels.SessionDraft): WorkbenchModels.SessionDraft? {
        if (current.sessionId != sessionId || current.revision != restoredRevision || current.text != text ||
            current.pendingOperationId != null
        ) return null
        return current.copy(text = "", revision = current.revision + 1, updatedAtMs = System.currentTimeMillis())
    }
}
