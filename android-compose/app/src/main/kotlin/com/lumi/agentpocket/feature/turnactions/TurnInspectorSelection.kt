package com.lumi.agentpocket

/** The native inspector follows a message in its own session as optimistic receipts reconcile. */
internal class TurnInspectorSelection private constructor(
    val sessionId: String,
    private val messageId: String,
    private val operationId: String,
    private val role: String
) {
    fun resolve(activeSessionId: String, map: PocketModels.ConversationMapData): PocketModels.TurnNode? {
        if (activeSessionId != sessionId || map.sessionId != sessionId) return null

        if (operationId.isNotEmpty()) {
            val matches = map.turns.filter { it.role == role && it.operationId == operationId }
            if (matches.isNotEmpty()) return matches.singleOrNull()
        }
        if (messageId.isEmpty()) return null
        return map.turns.singleOrNull { node ->
            node.id == messageId && node.role == role &&
                (operationId.isEmpty() || node.operationId.isNullOrBlank())
        }
    }

    companion object {
        fun from(sessionId: String, node: PocketModels.TurnNode): TurnInspectorSelection? {
            val messageId = node.id.orEmpty()
            val operationId = node.operationId.orEmpty().takeIf { node.role == "user" }.orEmpty()
            if (messageId.isBlank() && operationId.isBlank()) return null
            return TurnInspectorSelection(sessionId, messageId, operationId, node.role.orEmpty())
        }
    }
}
