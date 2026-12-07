package com.lumi.agentpocket

import androidx.compose.runtime.mutableStateMapOf

/** Only submitted operations survive leaving the chat. View, selection and composer state stay with the screen. */
internal class SessionTurnOperations {
    val gateway = TurnActionConfirmationState()
    val native = mutableStateMapOf<Triple<String, String, RemoteTurnAction>, RemoteTurnConfirmation>()

    fun detach() {
        // Publish native revocations to the transport before releasing the session.
        native.values.forEach { if (it.isUnsettled) it.revoke(RemoteTurnBlock.EXPIRED) }
        gateway.onLeaveSession()
    }

    val empty: Boolean get() = gateway.current == null && native.isEmpty()
}

internal class SessionTurnOperationStore {
    internal data class Key(val hostId: String, val credentials: String, val sessionId: String, val account: String)
    private class Entry(val operations: SessionTurnOperations = SessionTurnOperations(), var attached: Int = 0)
    private val sessions = mutableMapOf<Key, Entry>()

    fun open(key: Key): SessionTurnOperations {
        val entry = sessions.getOrPut(key) { Entry() }
        entry.attached++
        return entry.operations
    }

    fun leave(key: Key, operations: SessionTurnOperations) {
        val entry = sessions[key] ?: return
        if (entry.operations !== operations || --entry.attached > 0) return
        operations.detach()
        if (operations.empty) sessions.remove(key)
    }
}
