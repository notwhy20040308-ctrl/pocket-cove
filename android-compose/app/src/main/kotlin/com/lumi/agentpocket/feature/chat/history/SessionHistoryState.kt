package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** Shared by the loaders and stream callbacks for one controller. Message mutations use the controller monitor. */
internal class SessionHistoryState(
    val controller: SessionHistoryController,
    val appContext: Context,
    val store: PocketStore,
    val scope: CoroutineScope,
    val state: MutableStateFlow<AgentPocketUiState>,
    val directory: WorkbenchDirectoryController,
    val updates: AppUpdateController,
    val aux: SessionAuxController,
    val showToast: (String) -> Unit,
    val onObservedSubmission: (String, String) -> Unit,
    val startStream: (String, Long, Long, String) -> Unit,
    val onFailedSubmission: (String, String) -> Unit = { _, _ -> },
    val loadDraft: (String) -> WorkbenchModels.SessionDraft = { WorkbenchModels.SessionDraft(sessionId = it) },
    val onStaleUncertainReceipt: (String, String) -> Unit = { _, _ -> }
) {
    val activeMessages = mutableListOf<JSONObject>()
    // The reconnect handshake may change cursor scope before replacement history arrives.
    var messageGatewayScope = ""
    var messageEventSourceId = ""
    var nextBeforeCursor: String? = null
    var cachedHistoryTruncatedOnDisk: Boolean = false
    var latestEventId: String = ""
    var activeCursorScope = ""
    var activeEventSourceId: String = ""
    var repairFromTokens: List<String> = emptyList()
    @Volatile var idleTailReconcileJob: Job? = null
    @Volatile var pendingReconcileJob: Job? = null
    val lastPendingReconcileAtMs = AtomicLong(0L)
    val chatGeneration = AtomicLong(0L)
    val snapshotGuard = SessionRequestGuard()
    val capabilityGuard = SessionRequestGuard()
    @Volatile var hasSyncedCapabilitiesForCurrentChat: Boolean = false
    val cursorManager = ScopedSseCursorManager(
        reader = { key -> store.get(key, "") },
        writer = { key, value -> store.put(key, value) }
    )
    val progressCache = SessionRunProgressCache(store)
}
