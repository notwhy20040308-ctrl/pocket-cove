package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class PocketHandoffActions(
    private val appContext: Context,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val store: PocketStore,
    private val sender: SessionSendController,
    private val findOrBuildSessionItem: (String) -> PocketModels.SessionItem?,
    private val openChat: (PocketModels.SessionItem) -> Unit,
    private val closeChat: () -> Unit,
) {
    fun discussIssue(issue: BacklogModels.IssueItem, origin: HandoffOrigin): String? {
        val target = handoffTarget(issue.handoffSessionId)
        if (target == null) return appContext.localizedString(R.string.vm_err_no_coordinator)
        val owner = BacklogModels.resolveIssueAssignee(issue, state.value.sessions)
        val snippet = ProjectCoordinatorStore.formatIssueHandoffDraft(issue, owner)
        return bringHandoff(issue.id, issue.project, snippet, target, origin)
    }

    private fun handoffTarget(sessionId: String?): PocketModels.SessionItem? {
        if (sessionId.isNullOrBlank()) return null
        if (sessionId.startsWith("fixture:") &&
            !(state.value.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(sessionId))
        ) return null
        return findOrBuildSessionItem(sessionId)?.takeIf { it.id == sessionId }
    }

    private fun bringHandoff(
        id: String, project: String, snippet: String, target: PocketModels.SessionItem, origin: HandoffOrigin
    ): String? {
        val before = sender.loadDraft(target.id)
        if (before.pendingOperationId != null || target.id in state.value.sendingOperations) {
            return appContext.localizedString(R.string.vm_err_window_awaiting_receipt)
        }
        val existing = state.value.handoffDrafts[target.id]
        val pending = if (existing?.entryId == id && existing.text == before.text) {
            existing.returningTo(origin)
        } else {
            PendingHandoffDraft.insert(id, project, target.id, origin, before.text, snippet)
        }
        installHandoff(target, before, pending)
        return null
    }

    private fun installHandoff(
        target: PocketModels.SessionItem, before: WorkbenchModels.SessionDraft, pending: PendingHandoffDraft
    ) {
        if (state.value.activeSession?.id != target.id) openChat(target)
        sender.persistDraft(before.copy(text = pending.text, revision = before.revision + 1,
            updatedAtMs = System.currentTimeMillis()))
        state.update { it.copy(handoffDrafts = it.handoffDrafts + (target.id to pending)) }
    }

    private fun currentHandoff(expected: PendingHandoffDraft): PendingHandoffDraft? {
        val st = state.value
        val sid = expected.sessionId
        if (st.activeSession?.id != sid || sid in st.sendingOperations || st.activeDraft.pendingOperationId != null) return null
        return st.handoffDrafts[sid]?.takeIf {
            it.origin.hubKey == expected.origin.hubKey && it.entryId == expected.entryId && it.text == st.activeDraft.text
        }
    }

    private fun removeHandoff(pending: PendingHandoffDraft, restored: String) {
        state.update { it.copy(handoffDrafts = it.handoffDrafts - pending.sessionId) }
        sender.updateActiveDraft(restored)
    }

    fun undoHandoff(expected: PendingHandoffDraft): HandoffOrigin? {
        val pending = currentHandoff(expected) ?: return null
        removeHandoff(pending, pending.restoredText)
        val previous = pending.origin.previousSessionId
        if (previous == null) closeChat()
        else if (previous != pending.sessionId) findOrBuildSessionItem(previous)?.let(openChat)
        return pending.origin
    }

    fun moveHandoff(expected: PendingHandoffDraft, target: PocketModels.SessionItem): String? {
        val pending = currentHandoff(expected) ?: return null
        if (target.id == pending.sessionId) return null
        val before = sender.loadDraft(target.id)
        if (before.pendingOperationId != null || target.id in state.value.sendingOperations) {
            return appContext.localizedString(R.string.vm_err_target_awaiting_receipt)
        }
        val moved = pending.moveTo(target.id, before.text)
        removeHandoff(pending, pending.sourceAfterMove)
        installHandoff(target, before, moved)
        return null
    }

    fun discussIdea(idea: BacklogModels.IdeaItem, origin: HandoffOrigin): String? {
        val target = handoffTarget(idea.handoffSessionId)
        if (target == null) return appContext.localizedString(R.string.vm_err_no_coordinator)
        val snippet = ProjectCoordinatorStore.formatIdeaHandoffDraft(idea)
        return bringHandoff(idea.id, idea.project, snippet, target, origin)
    }

    fun prefillBoardFeedback(
        boardId: String,
        projectId: String,
        targetSessionId: String,
        snippet: String,
        origin: HandoffOrigin,
    ): String? {
        val target = handoffTarget(targetSessionId)
        if (target == null) return appContext.localizedString(R.string.vm_err_no_coordinator)
        val cleanSnippet = snippet.trim()
        if (cleanSnippet.isEmpty()) return null
        return bringHandoff(boardId, projectId, cleanSnippet, target, origin)
    }
}
