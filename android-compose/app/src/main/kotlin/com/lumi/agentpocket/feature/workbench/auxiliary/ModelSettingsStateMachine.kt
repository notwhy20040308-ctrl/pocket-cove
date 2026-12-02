package com.lumi.agentpocket

/**
 * Per-session monotonic concurrency guard for model-settings GET/PATCH operations.
 * Separates authoritative server snapshot/revision from user's pending selection so
 * stale GETs can never overwrite newer PATCHes and 409 conflicts update server revision
 * while preserving both the user's selection and the conflict indicator.
 */
internal class ModelSettingsStateMachine {
    data class Snapshot(
        val modelId: String,
        val thinking: String,
        val revision: String
    )

    data class ProjectedState(
        val applied: Boolean,
        val modelId: String,
        val thinking: String,
        val serverRevision: String,
        val serverModelId: String,
        val serverThinking: String,
        val conflictMessage: String?,
        val needsRevisionRefresh: Boolean = false
    )

    private data class SessionSlot(
        var nextSeq: Long = 0L,
        var lastCommittedSeq: Long = 0L,
        var latestSaveSeq: Long = 0L,
        var serverSnapshot: Snapshot? = null,
        var pendingModelId: String? = null,
        var pendingThinking: String? = null,
        var conflictMessage: String? = null
    )

    private val slots = HashMap<String, SessionSlot>()

    private fun slotFor(sid: String): SessionSlot =
        slots.getOrPut(sid) { SessionSlot() }

    @Synchronized
    fun beginFetch(sid: String): Long {
        val slot = slotFor(sid)
        slot.nextSeq += 1L
        return slot.nextSeq
    }

    @Synchronized
    fun beginSave(sid: String, selectedModelId: String, selectedThinking: String): Long {
        val slot = slotFor(sid)
        slot.nextSeq += 1L
        val seq = slot.nextSeq
        slot.latestSaveSeq = seq
        slot.pendingModelId = selectedModelId
        slot.pendingThinking = selectedThinking
        return seq
    }

    @Synchronized
    fun isSequenceCurrent(
        sid: String,
        seq: Long,
        requestConnectionGeneration: Long = 0L,
        currentConnectionGeneration: Long = requestConnectionGeneration
    ): Boolean {
        if (requestConnectionGeneration != currentConnectionGeneration) return false
        val slot = slots[sid] ?: return true
        val floor = maxOf(slot.lastCommittedSeq, slot.latestSaveSeq)
        return seq >= floor
    }

    @Synchronized
    fun currentServerSnapshot(sid: String): Snapshot? = slots[sid]?.serverSnapshot

    @Synchronized
    fun commitFetch(
        sid: String,
        seq: Long,
        snapshot: Snapshot,
        preserveConflict: Boolean,
        requestConnectionGeneration: Long = 0L,
        currentConnectionGeneration: Long = requestConnectionGeneration
    ): ProjectedState {
        val slot = slotFor(sid)
        if (requestConnectionGeneration != currentConnectionGeneration) {
            return rejected(slot)
        }
        val floor = maxOf(slot.lastCommittedSeq, slot.latestSaveSeq)
        if (seq < floor) {
            return rejected(slot)
        }
        slot.lastCommittedSeq = seq
        slot.serverSnapshot = snapshot
        val keepConflict = preserveConflict && !slot.conflictMessage.isNullOrBlank()
        if (keepConflict) {
            val effectiveModel = slot.pendingModelId?.ifBlank { snapshot.modelId } ?: snapshot.modelId
            val effectiveThinking = slot.pendingThinking ?: snapshot.thinking
            return ProjectedState(
                applied = true,
                modelId = effectiveModel,
                thinking = effectiveThinking,
                serverRevision = snapshot.revision,
                serverModelId = snapshot.modelId,
                serverThinking = snapshot.thinking,
                conflictMessage = slot.conflictMessage
            )
        }
        slot.pendingModelId = null
        slot.pendingThinking = null
        slot.conflictMessage = null
        return ProjectedState(
            applied = true,
            modelId = snapshot.modelId,
            thinking = snapshot.thinking,
            serverRevision = snapshot.revision,
            serverModelId = snapshot.modelId,
            serverThinking = snapshot.thinking,
            conflictMessage = null
        )
    }

    @Synchronized
    fun commitSaveSuccess(
        sid: String,
        seq: Long,
        snapshot: Snapshot,
        requestConnectionGeneration: Long = 0L,
        currentConnectionGeneration: Long = requestConnectionGeneration
    ): ProjectedState {
        val slot = slotFor(sid)
        if (requestConnectionGeneration != currentConnectionGeneration) {
            return rejected(slot)
        }
        if (seq < slot.lastCommittedSeq) {
            return rejected(slot)
        }
        slot.lastCommittedSeq = seq
        slot.serverSnapshot = snapshot
        slot.pendingModelId = null
        slot.pendingThinking = null
        slot.conflictMessage = null
        return ProjectedState(
            applied = true,
            modelId = snapshot.modelId,
            thinking = snapshot.thinking,
            serverRevision = snapshot.revision,
            serverModelId = snapshot.modelId,
            serverThinking = snapshot.thinking,
            conflictMessage = null
        )
    }

    @Synchronized
    fun commitSaveConflict(
        sid: String,
        seq: Long,
        selectedModelId: String,
        selectedThinking: String,
        conflictMessage: String,
        serverSnapshot: Snapshot? = null,
        serverRevision: String? = null,
        requestConnectionGeneration: Long = 0L,
        currentConnectionGeneration: Long = requestConnectionGeneration
    ): ProjectedState {
        val slot = slotFor(sid)
        if (requestConnectionGeneration != currentConnectionGeneration) {
            return rejected(slot)
        }
        if (seq < slot.lastCommittedSeq) {
            return rejected(slot)
        }
        val prevRev = slot.serverSnapshot?.revision.orEmpty()
        slot.lastCommittedSeq = seq
        slot.pendingModelId = selectedModelId
        slot.pendingThinking = selectedThinking
        slot.conflictMessage = conflictMessage

        val normalizedRev = serverRevision?.trim().orEmpty()
        val updatedServer = when {
            serverSnapshot != null -> {
                val rev = serverSnapshot.revision.ifBlank { normalizedRev.ifBlank { prevRev } }
                serverSnapshot.copy(revision = rev)
            }
            normalizedRev.isNotBlank() -> {
                val prev = slot.serverSnapshot
                Snapshot(
                    modelId = prev?.modelId.orEmpty(),
                    thinking = prev?.thinking.orEmpty(),
                    revision = normalizedRev
                )
            }
            else -> slot.serverSnapshot
        }
        if (updatedServer != null) {
            slot.serverSnapshot = updatedServer
        }
        val effectiveRev = updatedServer?.revision.orEmpty()
        val needsRefresh = effectiveRev.isBlank() || (prevRev.isNotBlank() && effectiveRev == prevRev && serverSnapshot == null)
        return ProjectedState(
            applied = true,
            modelId = selectedModelId,
            thinking = selectedThinking,
            serverRevision = effectiveRev,
            serverModelId = updatedServer?.modelId.orEmpty(),
            serverThinking = updatedServer?.thinking.orEmpty(),
            conflictMessage = conflictMessage,
            needsRevisionRefresh = needsRefresh
        )
    }

    @Synchronized
    fun commitSaveFailure(
        sid: String,
        seq: Long,
        requestConnectionGeneration: Long = 0L,
        currentConnectionGeneration: Long = requestConnectionGeneration
    ) {
        if (requestConnectionGeneration != currentConnectionGeneration) return
        val slot = slots[sid] ?: return
        if (seq >= slot.lastCommittedSeq && slot.conflictMessage.isNullOrBlank()) {
            slot.pendingModelId = null
            slot.pendingThinking = null
        }
    }

    @Synchronized
    fun clearSession(sid: String) {
        slots.remove(sid)
    }

    @Synchronized
    fun clearAll() {
        slots.clear()
    }

    private fun rejected(slot: SessionSlot): ProjectedState {
        val server = slot.serverSnapshot
        return ProjectedState(
            applied = false,
            modelId = slot.pendingModelId ?: server?.modelId.orEmpty(),
            thinking = slot.pendingThinking ?: server?.thinking.orEmpty(),
            serverRevision = server?.revision.orEmpty(),
            serverModelId = server?.modelId.orEmpty(),
            serverThinking = server?.thinking.orEmpty(),
            conflictMessage = slot.conflictMessage
        )
    }
}
