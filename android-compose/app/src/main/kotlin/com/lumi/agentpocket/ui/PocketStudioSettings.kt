package com.lumi.agentpocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class PocketStudioSettings(
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val aiStudio: AiStudioController,
    private val fetchSessionMapAndLatest: (String) -> Unit,
) {
    fun fetchAiStudioConfig() {
        val sid = state.value.activeSession?.id ?: return
        state.update { it.copy(aiStudioConfigLoading = true) }
        aiStudio.fetchStudioConfig(sid) { loaded ->
            state.update { st ->
                if (st.activeSession?.id != sid) st
                else st.copy(
                    aiStudioConfig = loaded ?: st.aiStudioConfig,
                    aiStudioConfigLoading = false
                )
            }
        }
    }

    fun patchAiStudioConfig(
        before: AiStudioConfigState,
        after: AiStudioConfigState,
        onDone: (Boolean) -> Unit = {}
    ) {
        val sid = state.value.activeSession?.id ?: return
        state.update { it.copy(aiStudioConfigSaving = true) }
        aiStudio.patchStudioConfig(sid, before, after) { ok ->
            state.update { st ->
                if (st.activeSession?.id != sid) st
                else st.copy(
                    aiStudioConfig = if (ok) after else st.aiStudioConfig,
                    aiStudioConfigSaving = false
                )
            }
            onDone(ok)
        }
    }

    fun performAiStudioTurnAction(
        command: AiStudioTurnCommand,
        onDone: (RemoteTurnReceipt) -> Unit
    ) {
        val allowed = { canSubmitStudioTurn(state.value, command) }
        if (!allowed()) {
            onDone(RemoteTurnReceipt.notSent)
            return
        }
        aiStudio.performTurnAction(command, allowed) { publish(command, it, onDone) }
    }

    fun readAiStudioTurnReceipt(command: AiStudioTurnCommand, onDone: (RemoteTurnReceipt) -> Unit) {
        val live = state.value
        if (!live.connMeta.online || live.activeSession?.id != command.sessionId) {
            onDone(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN))
            return
        }
        aiStudio.readTurnReceipt(command) { publish(command, it, onDone) }
    }

    private fun publish(command: AiStudioTurnCommand, receipt: RemoteTurnReceipt, onDone: (RemoteTurnReceipt) -> Unit) {
        onDone(receipt)
        if (state.value.activeSession?.id == command.sessionId &&
            receipt.status in setOf(RemoteTurnStatus.APPLIED, RemoteTurnStatus.COMPLETED)
        ) fetchSessionMapAndLatest(command.sessionId)
    }
}

internal fun canSubmitStudioTurn(live: AgentPocketUiState, command: AiStudioTurnCommand): Boolean {
    val authorization = command.authorization ?: return false
    if (authorization.revokedReason != null) return false
    val session = live.activeSession
    val block = when {
        session == null || live.chatOpenNonce != authorization.chatOpenNonce ||
            authorization.publisher !== live.nativeTurnWrites?.publisher -> RemoteTurnBlock.EXPIRED
        session.id != command.sessionId || !session.agent.orEmpty().trim().equals("aistudio", ignoreCase = true) ||
            live.mapData.sessionId != command.sessionId -> RemoteTurnBlock.CHANGED
        !live.connMeta.online || live.offlineDemoMode -> RemoteTurnBlock.OFFLINE
        !session.writable -> RemoteTurnBlock.READ_ONLY
        (authorization.publisher != null && "send" !in session.capabilities) ||
            command.target.authorized.none { it.aiStudioAction() == command.action } -> RemoteTurnBlock.WITHDRAWN
        command.target.matches(live.mapData, command.action) -> null
        else -> {
            val current = live.mapData.turns.singleOrNull { it.id == command.target.messageId }
                ?.let(AiStudioTurnSnapshot::from)
            if (current != null && current.authorized.none { it.aiStudioAction() == command.action }) {
                RemoteTurnBlock.WITHDRAWN
            } else {
                RemoteTurnBlock.CHANGED
            }
        }
    }
    if (block != null) authorization.revoke(block)
    return authorization.revokedReason == null
}
