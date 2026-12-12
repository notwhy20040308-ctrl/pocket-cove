package com.lumi.agentpocket

import com.lumi.agentpocket.SessionSendController.Companion.unlockMissingDraft
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class SessionDraftMemory {
    val drafts = ConcurrentHashMap<String, WorkbenchModels.SessionDraft>()
    val memoryLock = Any()
    val ioLock = Any()
}

internal class SessionSendDrafts(
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val history: SessionHistoryController,
    memory: SessionDraftMemory = SessionDraftMemory(),
    private val workbenchState: MutableStateFlow<AgentPocketUiState>? = null,
) {
    private val draftCache = memory.drafts
    private val draftMemLock = memory.memoryLock
    private val draftIoLock = memory.ioLock
    private val pendingDraftQueueLock = Any()
    private val pendingAsyncDraftSids = LinkedHashSet<String>()
    private var draftDrainRunning = false
    private val draftStateSyncJobs = ConcurrentHashMap<String, Job>()

    fun loadDraftIndex(): Set<String> {
        val raw = store.get("draft_index", "")
        if (raw.isBlank()) return emptySet()
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    private fun saveDraftIndex(ids: Set<String>) {
        store.put("draft_index", ids.joinToString("\n"))
    }

    fun loadDraft(sessionId: String): WorkbenchModels.SessionDraft {
        draftCache[sessionId]?.let { return it }
        if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
            return WorkbenchModels.SessionDraft(sessionId = sessionId)
        }
        val parsed = WorkbenchModels.parseDraft(sessionId, store.get("draft:$sessionId", ""))
        return draftCache.putIfAbsent(sessionId, parsed) ?: parsed
    }

    fun clearOfflineDemoDrafts() {
        synchronized(draftMemLock) {
            draftCache.keys.filter { WorkbenchFixtures.isOfflineDemoSessionId(it) }.forEach { draftCache.remove(it) }
            state.update { st ->
                val filteredIds = st.draftSessionIds.filterNot { WorkbenchFixtures.isOfflineDemoSessionId(it) }.toSet()
                val nextActive = if (WorkbenchFixtures.isOfflineDemoSessionId(st.activeDraft.sessionId)) {
                    WorkbenchModels.SessionDraft("")
                } else {
                    st.activeDraft
                }
                st.copy(draftSessionIds = filteredIds, activeDraft = nextActive)
            }
        }
    }

    private fun applyDraftInMemoryLocked(
        draft: WorkbenchModels.SessionDraft,
        acceptedSubmission: Boolean = false
    ): Pair<WorkbenchModels.SessionDraft, Set<String>> {
        draftCache[draft.sessionId] = draft
        var latestIds: Set<String> = emptySet()
        fun publish(st: AgentPocketUiState): AgentPocketUiState {
            val nextIds = st.draftSessionIds.toMutableSet()
            if (draft.text.isNotBlank()) nextIds.add(draft.sessionId) else nextIds.remove(draft.sessionId)
            latestIds = nextIds
            return st.copy(
                draftSessionIds = nextIds,
                handoffDrafts = st.handoffDrafts.reconcileHandoff(draft.sessionId, draft.text, acceptedSubmission),
                activeDraft = if (st.activeSession?.id == draft.sessionId) draft else st.activeDraft
            )
        }
        state.update(::publish)
        workbenchState?.update(::publish)
        return draft to latestIds
    }

    private fun enqueueAsyncDraftPersist(sessionId: String) {
        val shouldStartDrain: Boolean
        synchronized(pendingDraftQueueLock) {
            pendingAsyncDraftSids.add(sessionId)
            if (!draftDrainRunning) {
                draftDrainRunning = true
                shouldStartDrain = true
            } else {
                shouldStartDrain = false
            }
        }
        if (shouldStartDrain) {
            scope.launch(Dispatchers.IO) {
                drainAsyncDraftWrites()
            }
        }
    }

    private fun drainAsyncDraftWrites() {
        var exitedNormally = false
        try {
            while (true) {
                val sid = synchronized(pendingDraftQueueLock) {
                    val iter = pendingAsyncDraftSids.iterator()
                    if (!iter.hasNext()) {
                        draftDrainRunning = false
                        exitedNormally = true
                        return
                    }
                    val nextSid = iter.next()
                    iter.remove()
                    nextSid
                }
                val latestDraft = synchronized(draftMemLock) {
                    draftCache[sid]
                } ?: continue
                writeDraftToStore(latestDraft)
            }
        } finally {
            if (!exitedNormally) {
                synchronized(pendingDraftQueueLock) {
                    draftDrainRunning = false
                }
            }
        }
    }

    private fun writeDraftToStore(draft: WorkbenchModels.SessionDraft) {
        if (WorkbenchFixtures.isOfflineDemoSessionId(draft.sessionId)) return
        synchronized(draftIoLock) {
            val effectiveDraft = draftCache[draft.sessionId] ?: draft
            val effectiveIds = loadDraftIndex().toMutableSet()
                .apply {
                    if (effectiveDraft.text.isNotBlank()) add(effectiveDraft.sessionId) else remove(effectiveDraft.sessionId)
                }
            runCatching {
                store.put("draft:${effectiveDraft.sessionId}", WorkbenchModels.serializeDraft(effectiveDraft))
                saveDraftIndex(effectiveIds)
            }
        }
    }

    fun persistDraft(draft: WorkbenchModels.SessionDraft) {
        synchronized(draftMemLock) {
            applyDraftInMemoryLocked(draft)
        }
        enqueueAsyncDraftPersist(draft.sessionId)
    }

    fun latestDraft(sid: String): WorkbenchModels.SessionDraft = synchronized(draftMemLock) {
        draftCache[sid]
            ?: state.value.activeDraft.takeIf { it.sessionId == sid }
            ?: loadDraft(sid)
    }

    private fun scheduleDeferredDraftSync(sid: String) {
        val job = scope.launch(Dispatchers.Default) {
            delay(380L)
            // Keep live keystrokes in draftCache + ChatContinuity.editor and persist to disk off-thread
            // without mutating root AgentPocketUiState.activeDraft mid-typing (which rebuilt the 60-field
            // ChatProjection every 380ms pause and spiked composer.type animationUs to 13-20ms).
            val needsPersist = synchronized(draftMemLock) {
                draftCache[sid] != null
            }
            if (needsPersist) enqueueAsyncDraftPersist(sid)
        }
        draftStateSyncJobs.put(sid, job)?.cancel()
        job.invokeOnCompletion { draftStateSyncJobs.remove(sid, job) }
    }

    fun updateActiveDraft(newText: String) {
        val (sid, publishedImmediately) = synchronized(draftMemLock) {
            val st = state.value
            val activeSid = st.activeSession?.id ?: return
            val prev = draftCache[activeSid] ?: st.activeDraft
            if (prev.sessionId == activeSid && prev.text == newText) return
            val next = prev.copy(
                sessionId = activeSid,
                text = newText,
                revision = prev.revision + 1L,
                updatedAtMs = System.currentTimeMillis()
            )
            draftCache[activeSid] = next
            val stateDraft = st.activeDraft
            val needsImmediateStatePublish =
                stateDraft.sessionId != activeSid ||
                stateDraft.text.isBlank() != newText.isBlank() ||
                stateDraft.text.startsWith("/") != newText.startsWith("/") ||
                st.handoffDrafts.reconcileHandoff(activeSid, newText, false) != st.handoffDrafts
            if (needsImmediateStatePublish) {
                applyDraftInMemoryLocked(next)
            }
            activeSid to needsImmediateStatePublish
        }
        if (publishedImmediately) {
            draftStateSyncJobs.remove(sid)?.cancel()
            enqueueAsyncDraftPersist(sid)
        } else {
            scheduleDeferredDraftSync(sid)
        }
    }

    fun unlockPendingDraft(sid: String, operationId: String): Boolean {
        val diskFallback = if (draftCache.containsKey(sid)) null else loadDraft(sid)
        val toPersist = synchronized(draftMemLock) {
            val current = draftCache[sid]
                ?: state.value.activeDraft.takeIf { it.sessionId == sid }
                ?: diskFallback
                ?: return@synchronized null
            if (current.pendingOperationId != operationId) return@synchronized null
            val next = current.copy(pendingSubmitRevision = null, pendingOperationId = null)
            applyDraftInMemoryLocked(next, acceptedSubmission = false)
        }
        if (toPersist != null) {
            draftStateSyncJobs.remove(sid)?.cancel()
            synchronized(pendingDraftQueueLock) { pendingAsyncDraftSids.remove(sid) }
            writeDraftToStore(toPersist.first)
            return true
        }
        return false
    }

    fun settleDraft(sid: String, operationId: String, receiptState: String) {
        val diskFallback = if (draftCache.containsKey(sid)) null else loadDraft(sid)
        val normalizedState = normalizeReceiptState(receiptState)
        val toPersist = synchronized(draftMemLock) {
            val current = draftCache[sid]
                ?: state.value.activeDraft.takeIf { it.sessionId == sid }
                ?: diskFallback
                ?: WorkbenchModels.SessionDraft(sessionId = sid)
            val next = WorkbenchModels.reconcileSubmittedDraft(current, operationId, normalizedState)
            if (next != current) applyDraftInMemoryLocked(next, normalizedState in setOf("queued", "accepted", "completed", "applied")) else null
        }
        if (toPersist != null) {
            draftStateSyncJobs.remove(sid)?.cancel()
            synchronized(pendingDraftQueueLock) {
                pendingAsyncDraftSids.remove(sid)
            }
            writeDraftToStore(toPersist.first)
        }
    }

    fun linkSubmission(sid: String, draft: WorkbenchModels.SessionDraft, submitRevision: Long, opId: String) {
        val submitted = synchronized(draftMemLock) {
            val current = draftCache[sid]
                ?: state.value.activeDraft.takeIf { it.sessionId == sid }
                ?: draft
            applyDraftInMemoryLocked(
                current.copy(
                    sessionId = sid,
                    pendingSubmitRevision = submitRevision,
                    pendingOperationId = opId
                )
            )
        }
        draftStateSyncJobs.remove(sid)?.cancel()
        synchronized(pendingDraftQueueLock) { pendingAsyncDraftSids.remove(sid) }
        writeDraftToStore(submitted.first)
    }

    fun isPending(sid: String, operationId: String): Boolean = synchronized(draftMemLock) {
        val current = draftCache[sid] ?: state.value.activeDraft.takeIf { it.sessionId == sid }
        current?.pendingOperationId == operationId
    }

    fun settleObservedSubmission(sid: String, operationId: String): Boolean {
        val settledInMemory = synchronized(draftMemLock) {
            val current = draftCache[sid]
                ?: state.value.activeDraft.takeIf { it.sessionId == sid }
                ?: return@synchronized false
            if (current.pendingOperationId != operationId) return@synchronized false
            val next = WorkbenchModels.reconcileSubmittedDraft(current, operationId, "completed")
            if (next != current) {
                applyDraftInMemoryLocked(next, acceptedSubmission = true)
                true
            } else {
                false
            }
        }
        if (settledInMemory) {
            draftStateSyncJobs.remove(sid)?.cancel()
            enqueueAsyncDraftPersist(sid)
            state.update {
                if (it.activeSession?.id == sid) it.copy(steerConflict = null) else it
            }
        }
        return settledInMemory
    }

    fun restoreSubmittedAttachments(sid: String, payload: JSONObject) {
        val arr = payload.optJSONArray("attachments") ?: return
        val restored = (0 until arr.length()).mapNotNull { index ->
            val attachment = arr.optJSONObject(index) ?: return@mapNotNull null
            val id = attachment.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val mime = attachment.optString("mimeType").ifBlank { attachment.optString("mediaType", "application/octet-stream") }
            val bytes = attachment.optLong("bytes", -1L).let { if (it >= 0L) it else attachment.optLong("byteLength", 0L) }
            PendingAttachmentItem(name = attachment.optString("name", "附件"), mimeType = mime,
                size = bytes, isImage = mime.startsWith("image/"),
                serverId = id, serverObj = attachment, state = "ready", uploadProgress = 100)
        }
        if (restored.isEmpty()) return
        state.update { current ->
            if (current.activeSession?.id == sid) {
                val existing = current.pendingAttachments.map { it.serverId }.toSet()
                val next = current.pendingAttachments + restored.filterNot { it.serverId in existing }
                current.copy(
                    pendingAttachments = next,
                    pendingAttachmentsBySession = if (next.isEmpty()) current.pendingAttachmentsBySession - sid else current.pendingAttachmentsBySession + (sid to next)
                )
            } else {
                val existingList = current.pendingAttachmentsBySession[sid].orEmpty()
                val existingIds = existingList.map { it.serverId }.toSet()
                val next = existingList + restored.filterNot { it.serverId in existingIds }
                current.copy(
                    pendingAttachmentsBySession = if (next.isEmpty()) current.pendingAttachmentsBySession - sid else current.pendingAttachmentsBySession + (sid to next)
                )
            }
        }
    }

    fun releaseMissingReceipt(sid: String, operationId: String): Boolean {
        if (state.value.sendingOperations[sid] == operationId) return false
        val fallback = loadDraft(sid)
        var unlockedDraft: WorkbenchModels.SessionDraft? = null
        val pending = synchronized(draftMemLock) {
            val current = draftCache[sid] ?: state.value.activeDraft.takeIf { it.sessionId == sid } ?: fallback
            val next = unlockMissingDraft(current, operationId, state.value.sendingOperations[sid])
            val row = store.pendingOperations(sid).firstOrNull { it.optString("operationId") == operationId }
            if (row != null) {
                // Gateway explicitly returned 404 for this operation: retire local tracking so it
                // is no longer uncertain or resurfaced as pending on reload.
                row.put("receiptState", "rejected")
                    .put("status", "rejected")
                    .put("reasonCode", "OPERATION_NOT_FOUND")
                store.upsertOperation(operationId, sid, "rejected", row)
            }
            if (next != null) {
                applyDraftInMemoryLocked(next)
                unlockedDraft = next
            }
            row
        }
        unlockedDraft?.let { settled ->
            draftStateSyncJobs.remove(sid)?.cancel()
            synchronized(pendingDraftQueueLock) { pendingAsyncDraftSids.remove(sid) }
            writeDraftToStore(settled)
            if (pending != null) restoreSubmittedAttachments(sid, pending)
        }
        val removedFromStream = history.removeLocalOptimisticOperation(operationId, sid)
        if (removedFromStream) {
            history.persistActiveMessagesCache(sid)
        }
        var removedFromQueue = false
        state.update {
            if (it.activeSession?.id != sid) it else {
                val nextQueued = QueuedOperationsLogic.removeQueuedItem(it.queuedOperations, operationId)
                removedFromQueue = nextQueued.size != it.queuedOperations.size
                if (removedFromStream || removedFromQueue || pending != null) {
                    it.copy(
                        queuedOperations = nextQueued,
                        mapData = if (removedFromStream) history.buildMapData(sid) else it.mapData
                    )
                } else it
            }
        }
        return unlockedDraft != null || pending != null || removedFromStream || removedFromQueue
    }
}
