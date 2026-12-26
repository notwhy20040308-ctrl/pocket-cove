package com.lumi.agentpocket

import java.util.Locale

data class CollabSourceAnchor(
    val gatewayId: String? = null,
    val sessionId: String = "",
    val messageRef: String? = null,
    val label: String? = null,
) {
    fun displayLabel(): String =
        label?.takeIf { it.isNotBlank() }
            ?: messageRef?.takeIf { it.isNotBlank() }
            ?: BacklogModels.shortSessionTag(sessionId)

    fun toJumpTarget(): CollabJumpTarget? =
        sessionId.trim().takeIf { it.isNotEmpty() }?.let { sid ->
            CollabJumpTarget(
                gatewayId = gatewayId?.trim()?.ifBlank { null },
                sessionId = sid,
                messageRef = messageRef?.trim()?.ifBlank { null },
            )
        }
}

data class CollabJumpTarget(
    val gatewayId: String? = null,
    val sessionId: String,
    val messageRef: String? = null,
)

data class CollabArtifact(
    val path: String,
    val label: String = "",
    val kind: String = "",
    val sha256: String? = null,
    val sessionId: String? = null,
    val sha256Status: String? = null,
) {
    fun displayName(): String =
        label.trim().ifBlank { path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path } }

    fun isVerified(): Boolean = sha256Status.equals("verified", ignoreCase = true)

    fun isChangedOnDisk(): Boolean = sha256Status.equals("changed_on_disk", ignoreCase = true)

    fun isUnavailable(): Boolean = sha256Status.equals("unavailable", ignoreCase = true)
}

data class CollabDecision(
    val entryId: String,
    val scopeKey: String,
    val summary: String,
    val authorSessionId: String = "",
    val authorRole: String = "",
    val sourceAnchor: CollabSourceAnchor? = null,
    val seq: Int = 0,
    val createdAt: String = "",
    val status: String = "active",
    val supersededBy: String? = null,
) {
    fun isWithdrawn(): Boolean = status.equals("withdrawn", ignoreCase = true)

    fun isSuperseded(): Boolean = !supersededBy.isNullOrBlank() || status.equals("superseded", ignoreCase = true)
}

data class CollabConflictCandidate(
    val entryId: String,
    val summary: String,
    val authorSessionId: String = "",
    val authorRole: String = "",
    val sourceAnchor: CollabSourceAnchor? = null,
    val createdAt: String = "",
)

data class CollabConflictScope(
    val scopeKey: String,
    val headEntryId: String,
    val headSummary: String,
    val headAuthorRole: String = "",
    val candidates: List<CollabConflictCandidate> = emptyList(),
)

data class CollabLiveSession(
    val platform: String = "",
    val status: String = "",
    val writable: Boolean = false,
    val title: String = "",
) {
    fun isRunning(): Boolean = status.trim().lowercase(Locale.ROOT) in setOf("running", "streaming", "working")

    fun isIdle(): Boolean = status.trim().lowercase(Locale.ROOT) in setOf("idle", "ready", "waiting", "standby")

    fun isOffline(): Boolean = status.trim().lowercase(Locale.ROOT) in setOf("offline", "unreachable", "ended", "")
}

data class CollabHandoff(
    val handoffId: String,
    val title: String,
    val version: Int = 1,
    val state: String = "open",
    val assigneeGatewayId: String? = null,
    val assigneeSessionId: String? = null,
    val assigneeRole: String = "",
    val acceptorGatewayId: String? = null,
    val acceptorSessionId: String? = null,
    val acceptorRole: String = "",
    val inputDecisionIds: List<String> = emptyList(),
    val staleDecisionIds: List<String> = emptyList(),
    val deliveryVersion: Int = 0,
    val deliveryEntryId: String? = null,
    val artifacts: List<CollabArtifact> = emptyList(),
    val rejectionReason: String? = null,
    val rejectionNextStep: String? = null,
    val updatedAt: String = "",
    val liveAssignee: CollabLiveSession? = null,
) {
    private fun normalizedState(): String = state.trim().lowercase(Locale.ROOT)

    fun isWaitingPickup(): Boolean = normalizedState() in setOf("open", "waiting", "unclaimed")

    fun isClaimed(): Boolean = normalizedState() in setOf("claimed", "in_progress")

    fun isDelivered(): Boolean = normalizedState() in setOf("delivered", "pending_acceptance")

    fun isPaused(): Boolean = normalizedState() in setOf("paused", "input_stale", "paused_stale_input")

    fun isRejected(): Boolean = normalizedState() == "rejected"

    fun isAccepted(): Boolean = normalizedState() in setOf("accepted", "settled", "completed")

    fun hasStaleInputs(): Boolean = staleDecisionIds.isNotEmpty() || isPaused()

    fun isOpen(): Boolean = !isAccepted()

    fun assigneeJumpTarget(): CollabJumpTarget? =
        assigneeSessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { sid ->
            CollabJumpTarget(
                gatewayId = assigneeGatewayId?.trim()?.ifBlank { null },
                sessionId = sid,
            )
        }
}

data class CollabMember(
    val gatewayId: String = "",
    val sessionId: String,
    val roleTier: String = "worker",
    val roleLabel: String = "",
    val lastReadSeq: Int = 0,
    val ackedDecisions: Map<String, String> = emptyMap(),
    val liveStatus: String? = null,
    val liveWritable: Boolean? = null,
    val platform: String? = null,
    val title: String? = null,
) {
    fun displayName(): String =
        roleLabel.trim().ifBlank { title?.trim().orEmpty() }.ifBlank { BacklogModels.shortSessionTag(sessionId) }

    fun isRunning(): Boolean = liveStatus?.trim()?.lowercase(Locale.ROOT) in setOf("running", "streaming", "working")
}

data class CollabEntry(
    val id: String,
    val seq: Int = 0,
    val entryType: String = "note",
    val audience: String = "project",
    val authorGatewayId: String? = null,
    val authorSessionId: String = "",
    val authorRole: String = "",
    val sourceAnchor: CollabSourceAnchor? = null,
    val scopeKey: String? = null,
    val baseEntryId: String? = null,
    val supersedesEntryId: String? = null,
    val supersededBy: String? = null,
    val handoffId: String? = null,
    val replyToEntryId: String? = null,
    val summary: String = "",
    val artifacts: List<CollabArtifact> = emptyList(),
    val createdAt: String = "",
)

data class CollabDelivery(
    val deliveryId: String,
    val entryId: String = "",
    val handoffId: String? = null,
    val handoffVersion: Int? = null,
    val reason: String = "",
    val targetGatewayId: String = "",
    val targetSessionId: String = "",
    val status: String = "pending",
    val gatewayOpId: String? = null,
    val attempts: Int = 0,
    val updatedAt: String = "",
)

data class CollabCounts(
    val total: Int = 0,
    val active: Int = 0,
    val conflicts: Int = 0,
    val waitingHandoff: Int = 0,
    val waitingDirector: Int = 0,
)

data class CollabTopicSummary(
    val id: String,
    val project: String,
    val title: String,
    val linkedKind: String? = null,
    val linkedId: String? = null,
    val visibilityScope: String = "project",
    val lifecycle: String = "active",
    val hasConflict: Boolean = false,
    val openHandoffCount: Int = 0,
    val waitingDirector: Boolean = false,
    val latestSeq: Int = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
    val activeDecisions: List<CollabDecision> = emptyList(),
    val conflictScopes: List<CollabConflictScope> = emptyList(),
    val handoffs: List<CollabHandoff> = emptyList(),
    val members: List<CollabMember> = emptyList(),
    val allowedActions: List<String> = emptyList(),
) {
    val hubKey: String get() = "collab:${project.length}:$project:$id"

    val isSettled: Boolean
        get() = lifecycle.trim().lowercase(Locale.ROOT) in setOf("settled", "archived", "closed")

    val effectiveHasConflict: Boolean
        get() = hasConflict || conflictScopes.isNotEmpty()

    val hasWaitingHandoff: Boolean
        get() = openHandoffCount > 0 || handoffs.any { it.isOpen() }

    val needsAttention: Boolean
        get() = effectiveHasConflict || waitingDirector || handoffs.any { it.isDelivered() || it.isWaitingPickup() || it.isRejected() }

    fun can(action: String): Boolean = allowedActions.any { it.equals(action, ignoreCase = true) }

    fun linkedBadge(): String? = linkedId?.trim()?.takeIf { it.isNotEmpty() }
}

data class CollabTopicDetail(
    val summary: CollabTopicSummary,
    val decisionHistory: List<CollabDecision> = emptyList(),
    val entries: List<CollabEntry> = emptyList(),
    val deliveries: List<CollabDelivery> = emptyList(),
)

data class CollabTopicsSnapshot(
    val topics: List<CollabTopicSummary> = emptyList(),
    val counts: CollabCounts = CollabCounts(),
)
