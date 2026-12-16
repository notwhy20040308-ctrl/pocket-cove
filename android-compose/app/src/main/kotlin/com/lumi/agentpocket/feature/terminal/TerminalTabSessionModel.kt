package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import java.util.UUID

internal enum class TerminalConnectionState {
    Disconnected,
    Connecting,
    Connected,
    Reconnecting,
    AwaitingTransportBinding,
}

internal enum class TerminalTransportCapability {
    ReadyDirectSsh,
    AwaitingMobileSshBinding,
    SshUnavailable,
    NetworkOffline,
    Unknown,
}

internal enum class PendingCommandState {
    InFlight,
    AwaitingVerification,
    Confirmed,
    Cancelled,
}

@Immutable
internal data class PendingInteractiveCommand(
    val commandId: String,
    val command: String,
    val submittedAtMs: Long,
    val state: PendingCommandState,
    val replayAllowed: Boolean = false,
)

internal enum class ManagedTaskState {
    Running,
    Succeeded,
    Failed,
    Cancelled,
    Unknown,
    ;

    val isTerminal: Boolean
        get() = this == Succeeded || this == Failed || this == Cancelled
}

@Immutable
internal data class ManagedTaskRecord(
    val taskId: String,
    val command: String,
    val state: ManagedTaskState,
    val outputTail: String = "",
    val exitCode: Int? = null,
    val updatedAtMs: Long = 0L,
    val disconnectedWhileRunning: Boolean = false,
)

@Immutable
internal data class ManagedTaskSnapshot(
    val taskId: String,
    val state: ManagedTaskState,
    val outputTail: String,
    val exitCode: Int?,
    val updatedAtMs: Long = 0L,
)

@Immutable
internal data class TerminalTabSession(
    val tabId: String,
    val paneId: String,
    val gatewayId: String,
    val hostLabel: String,
    val title: String,
    val workingDir: String = "~",
    val bufferLines: List<String> = emptyList(),
    val draftInput: String = "",
    val connectionState: TerminalConnectionState = TerminalConnectionState.Disconnected,
    val transportCapability: TerminalTransportCapability = TerminalTransportCapability.Unknown,
    val pendingCommand: PendingInteractiveCommand? = null,
    val managedTasks: List<ManagedTaskRecord> = emptyList(),
    val autoReplayedCount: Int = 0,
    val createdAtMs: Long = 0L,
)

@Immutable
internal data class TerminalWorkspaceState(
    val tabs: List<TerminalTabSession> = emptyList(),
    val activeTabByPane: Map<String, String> = emptyMap(),
    val focusedPaneId: String = DEFAULT_PANE_ID,
    val dualPaneEnabled: Boolean = false,
) {
    fun tabById(tabId: String): TerminalTabSession? = tabs.firstOrNull { it.tabId == tabId }

    fun tabsInPane(paneId: String): List<TerminalTabSession> = tabs.filter { it.paneId == paneId }

    fun activeTabInPane(paneId: String): TerminalTabSession? {
        val activeId = activeTabByPane[paneId]
        return tabs.firstOrNull { it.paneId == paneId && it.tabId == activeId }
            ?: tabs.firstOrNull { it.paneId == paneId }
    }

    fun focusedTab(): TerminalTabSession? =
        activeTabInPane(focusedPaneId) ?: tabs.firstOrNull()

    companion object {
        const val DEFAULT_PANE_ID = "pane-primary"
        const val SECONDARY_PANE_ID = "pane-secondary"
        const val MAX_BUFFER_LINES = 400
    }
}

@Immutable
internal data class TerminalSubmitResult(
    val state: TerminalWorkspaceState,
    val dispatched: Boolean,
    val blockedReason: String? = null,
)

/**
 * Pure Kotlin state machine for multi-tab & tablet dual-pane independent terminal sessions.
 *
 * Enforces T07 invariants:
 * 1. Concurrent tabs/panes keep completely isolated draft input, focus, workingDir, and buffers.
 * 2. On disconnect, in-flight normal interactive commands transition to [PendingCommandState.AwaitingVerification]
 *    and are NEVER auto-replayed on reconnect or falsely marked [PendingCommandState.Confirmed].
 * 3. Target-managed tasks ([ManagedTaskRecord]) survive disconnect and reconcile by `taskId`
 *    with verifiable `outputTail` and `exitCode`.
 */
internal object TerminalTabSessionManager {

    fun resolveTransportCapability(
        maintenance: DeviceMaintenanceStatus?,
        nativeSshBound: Boolean = false,
    ): TerminalTransportCapability {
        if (maintenance == null) return TerminalTransportCapability.Unknown
        if (maintenance.network.state == NetworkLinkState.OFFLINE) {
            return TerminalTransportCapability.NetworkOffline
        }
        return when {
            maintenance.ssh.available && nativeSshBound -> TerminalTransportCapability.ReadyDirectSsh
            maintenance.ssh.available -> TerminalTransportCapability.AwaitingMobileSshBinding
            maintenance.ssh.state == SshMaintenanceState.UNKNOWN -> TerminalTransportCapability.Unknown
            else -> TerminalTransportCapability.SshUnavailable
        }
    }

    fun initialConnectionState(capability: TerminalTransportCapability): TerminalConnectionState =
        when (capability) {
            TerminalTransportCapability.AwaitingMobileSshBinding -> TerminalConnectionState.AwaitingTransportBinding
            TerminalTransportCapability.ReadyDirectSsh -> TerminalConnectionState.Connected
            TerminalTransportCapability.SshUnavailable,
            TerminalTransportCapability.NetworkOffline,
            TerminalTransportCapability.Unknown,
            -> TerminalConnectionState.Disconnected
        }

    fun createInitialWorkspace(
        host: HostEntry,
        maintenance: DeviceMaintenanceStatus? = null,
        dualPane: Boolean = false,
        nativeSshBound: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): TerminalWorkspaceState {
        val capability = resolveTransportCapability(maintenance, nativeSshBound)
        val connState = initialConnectionState(capability)
        val (workspace, _) = openTab(
            state = TerminalWorkspaceState(dualPaneEnabled = dualPane),
            gatewayId = host.gatewayId.ifBlank { host.hostId },
            hostLabel = host.displayTitle(),
            paneId = TerminalWorkspaceState.DEFAULT_PANE_ID,
            workingDir = "~",
            transportCapability = capability,
            connectionState = connState,
            nowMs = nowMs,
        )
        return workspace
    }

    fun openTab(
        state: TerminalWorkspaceState,
        gatewayId: String,
        hostLabel: String,
        paneId: String = state.focusedPaneId,
        workingDir: String = "~",
        title: String? = null,
        transportCapability: TerminalTransportCapability = TerminalTransportCapability.AwaitingMobileSshBinding,
        connectionState: TerminalConnectionState = initialConnectionState(transportCapability),
        tabId: String = "term-${UUID.randomUUID().toString().take(8)}",
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<TerminalWorkspaceState, TerminalTabSession> {
        val cleanPane = paneId.ifBlank { TerminalWorkspaceState.DEFAULT_PANE_ID }
        val nextIndex = state.tabs.size + 1
        val resolvedTitle = title?.trim().orEmpty().ifEmpty { "$hostLabel #$nextIndex" }
        val session = TerminalTabSession(
            tabId = tabId,
            paneId = cleanPane,
            gatewayId = gatewayId.trim(),
            hostLabel = hostLabel.trim().ifEmpty { gatewayId.take(8) },
            title = resolvedTitle,
            workingDir = workingDir.trim().ifEmpty { "~" },
            connectionState = connectionState,
            transportCapability = transportCapability,
            createdAtMs = nowMs,
        )
        val nextState = state.copy(
            tabs = state.tabs + session,
            activeTabByPane = state.activeTabByPane + (cleanPane to session.tabId),
            focusedPaneId = cleanPane,
        )
        return nextState to session
    }

    fun closeTab(state: TerminalWorkspaceState, tabId: String): TerminalWorkspaceState {
        val target = state.tabById(tabId) ?: return state
        val remaining = state.tabs.filterNot { it.tabId == tabId }
        val nextActive = state.activeTabByPane.toMutableMap()
        if (nextActive[target.paneId] == tabId) {
            val replacement = remaining.firstOrNull { it.paneId == target.paneId }
            if (replacement != null) {
                nextActive[target.paneId] = replacement.tabId
            } else {
                nextActive.remove(target.paneId)
            }
        }
        val nextFocused = if (nextActive.containsKey(state.focusedPaneId)) {
            state.focusedPaneId
        } else {
            nextActive.keys.firstOrNull() ?: TerminalWorkspaceState.DEFAULT_PANE_ID
        }
        return state.copy(
            tabs = remaining,
            activeTabByPane = nextActive,
            focusedPaneId = nextFocused,
        )
    }

    fun selectTab(state: TerminalWorkspaceState, tabId: String): TerminalWorkspaceState {
        val target = state.tabById(tabId) ?: return state
        return state.copy(
            activeTabByPane = state.activeTabByPane + (target.paneId to target.tabId),
            focusedPaneId = target.paneId,
        )
    }

    fun focusPane(state: TerminalWorkspaceState, paneId: String): TerminalWorkspaceState {
        if (paneId.isBlank()) return state
        return state.copy(focusedPaneId = paneId)
    }

    fun setDualPane(state: TerminalWorkspaceState, enabled: Boolean): TerminalWorkspaceState =
        state.copy(dualPaneEnabled = enabled)

    fun updateDraftInput(
        state: TerminalWorkspaceState,
        tabId: String,
        draft: String,
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        tab.copy(draftInput = draft)
    }

    /**
     * Routes keyboard input exclusively to the active tab in [TerminalWorkspaceState.focusedPaneId].
     */
    fun typeIntoFocusedPane(state: TerminalWorkspaceState, text: String): TerminalWorkspaceState {
        val target = state.focusedTab() ?: return state
        return updateDraftInput(state, target.tabId, target.draftInput + text)
    }

    fun updateWorkingDir(
        state: TerminalWorkspaceState,
        tabId: String,
        workingDir: String,
    ): TerminalWorkspaceState {
        val clean = workingDir.trim().ifEmpty { return state }
        return updateTab(state, tabId) { tab ->
            tab.copy(workingDir = clean)
        }
    }

    fun appendOutput(
        state: TerminalWorkspaceState,
        tabId: String,
        lines: List<String>,
    ): TerminalWorkspaceState {
        if (lines.isEmpty()) return state
        return updateTab(state, tabId) { tab ->
            tab.copy(bufferLines = (tab.bufferLines + lines).takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES))
        }
    }

    /**
     * Submits a normal interactive command on [tabId].
     * Never queues offline commands when disconnected or awaiting SSH transport binding.
     */
    fun submitInteractiveCommand(
        state: TerminalWorkspaceState,
        tabId: String,
        command: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        commandId: String = "cmd-${UUID.randomUUID().toString().take(8)}",
    ): TerminalSubmitResult {
        val tab = state.tabById(tabId)
            ?: return TerminalSubmitResult(state = state, dispatched = false, blockedReason = "TAB_NOT_FOUND")
        val raw = (command ?: tab.draftInput).trim()
        if (raw.isEmpty()) {
            return TerminalSubmitResult(state = state, dispatched = false, blockedReason = "EMPTY_COMMAND")
        }
        if (tab.connectionState != TerminalConnectionState.Connected) {
            val notice = "[not sent · ${tab.connectionState.name}] $raw"
            val next = updateTab(state, tabId) { current ->
                current.copy(
                    draftInput = "",
                    bufferLines = (current.bufferLines + notice).takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES),
                )
            }
            return TerminalSubmitResult(
                state = next,
                dispatched = false,
                blockedReason = tab.connectionState.name,
            )
        }
        val pending = PendingInteractiveCommand(
            commandId = commandId,
            command = raw,
            submittedAtMs = nowMs,
            state = PendingCommandState.InFlight,
            replayAllowed = false,
        )
        val next = updateTab(state, tabId) { current ->
            current.copy(
                draftInput = "",
                pendingCommand = pending,
                bufferLines = (current.bufferLines + "$ $raw").takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES),
            )
        }
        return TerminalSubmitResult(state = next, dispatched = true)
    }

    /**
     * Marks an in-flight interactive command as confirmed ONLY while connected and still [PendingCommandState.InFlight].
     * Never confirms an [PendingCommandState.AwaitingVerification] command automatically.
     */
    fun markInteractiveCommandCompleted(
        state: TerminalWorkspaceState,
        tabId: String,
        commandId: String,
        outputLines: List<String> = emptyList(),
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        val pending = tab.pendingCommand
        if (tab.connectionState != TerminalConnectionState.Connected ||
            pending == null ||
            pending.commandId != commandId ||
            pending.state != PendingCommandState.InFlight
        ) {
            return@updateTab tab
        }
        tab.copy(
            pendingCommand = pending.copy(state = PendingCommandState.Confirmed),
            bufferLines = (tab.bufferLines + outputLines).takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES),
        )
    }

    /**
     * Explicit human verification resolution after checking host state manually.
     */
    fun acknowledgePendingVerification(
        state: TerminalWorkspaceState,
        tabId: String,
        confirmedExecuted: Boolean,
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        val pending = tab.pendingCommand ?: return@updateTab tab
        if (pending.state != PendingCommandState.AwaitingVerification) return@updateTab tab
        tab.copy(
            pendingCommand = pending.copy(
                state = if (confirmedExecuted) PendingCommandState.Confirmed else PendingCommandState.Cancelled,
            ),
        )
    }

    fun startManagedTask(
        state: TerminalWorkspaceState,
        tabId: String,
        taskId: String,
        command: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TerminalWorkspaceState {
        val cleanId = taskId.trim()
        val cleanCmd = command.trim()
        if (cleanId.isEmpty() || cleanCmd.isEmpty()) return state
        return updateTab(state, tabId) { tab ->
            val record = ManagedTaskRecord(
                taskId = cleanId,
                command = cleanCmd,
                state = ManagedTaskState.Running,
                outputTail = "",
                exitCode = null,
                updatedAtMs = nowMs,
                disconnectedWhileRunning = false,
            )
            val updated = tab.managedTasks.filterNot { it.taskId == cleanId } + record
            tab.copy(managedTasks = updated)
        }
    }

    /**
     * Handles connection loss on [tabId] without touching any other tab.
     * - Normal interactive [PendingCommandState.InFlight] command becomes [PendingCommandState.AwaitingVerification]
     *   (never falsely marked completed, replayAllowed remains false).
     * - Running managed tasks remain [ManagedTaskState.Running] with `disconnectedWhileRunning = true`.
     */
    fun onDisconnect(
        state: TerminalWorkspaceState,
        tabId: String,
        reason: String = "",
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        val nextPending = tab.pendingCommand?.let { pending ->
            if (pending.state == PendingCommandState.InFlight) {
                pending.copy(state = PendingCommandState.AwaitingVerification, replayAllowed = false)
            } else {
                pending
            }
        }
        val nextTasks = tab.managedTasks.map { task ->
            if (task.state == ManagedTaskState.Running) {
                task.copy(disconnectedWhileRunning = true)
            } else {
                task
            }
        }
        val note = if (reason.isNotBlank()) "[disconnected: $reason]" else "[disconnected]"
        tab.copy(
            connectionState = TerminalConnectionState.Disconnected,
            pendingCommand = nextPending,
            managedTasks = nextTasks,
            bufferLines = (tab.bufferLines + note).takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES),
        )
    }

    /**
     * Reconnects [tabId] and reconciles target-managed tasks by `taskId`.
     * NEVER auto-replays any pending interactive command and NEVER marks an unverified command completed.
     */
    fun onReconnect(
        state: TerminalWorkspaceState,
        tabId: String,
        managedSnapshots: List<ManagedTaskSnapshot> = emptyList(),
        dispatchInteractive: ((String) -> Unit)? = null,
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        // Intentionally never call dispatchInteractive for pendingCommand (T07 non-replay invariant).
        val snapshotById = managedSnapshots.associateBy { it.taskId }
        val reconciledTasks = tab.managedTasks.map { existing ->
            val snap = snapshotById[existing.taskId]
            if (snap != null) {
                existing.copy(
                    state = snap.state,
                    outputTail = snap.outputTail,
                    exitCode = snap.exitCode,
                    updatedAtMs = if (snap.updatedAtMs > 0L) snap.updatedAtMs else existing.updatedAtMs,
                    disconnectedWhileRunning = false,
                )
            } else {
                existing
            }
        }
        val knownIds = tab.managedTasks.mapTo(mutableSetOf()) { it.taskId }
        val newlyObserved = managedSnapshots
            .filter { it.taskId.isNotBlank() && it.taskId !in knownIds }
            .map { snap ->
                ManagedTaskRecord(
                    taskId = snap.taskId,
                    command = snap.taskId,
                    state = snap.state,
                    outputTail = snap.outputTail,
                    exitCode = snap.exitCode,
                    updatedAtMs = snap.updatedAtMs,
                    disconnectedWhileRunning = false,
                )
            }
        tab.copy(
            connectionState = TerminalConnectionState.Connected,
            // Preserve PendingCommandState.AwaitingVerification untouched!
            pendingCommand = tab.pendingCommand,
            managedTasks = reconciledTasks + newlyObserved,
            bufferLines = (tab.bufferLines + "[reconnected]").takeLast(TerminalWorkspaceState.MAX_BUFFER_LINES),
        )
    }

    fun reconcileManagedTask(
        state: TerminalWorkspaceState,
        tabId: String,
        snapshot: ManagedTaskSnapshot,
    ): TerminalWorkspaceState = updateTab(state, tabId) { tab ->
        val updated = tab.managedTasks.map { task ->
            if (task.taskId != snapshot.taskId) {
                task
            } else {
                task.copy(
                    state = snapshot.state,
                    outputTail = snapshot.outputTail,
                    exitCode = snapshot.exitCode,
                    updatedAtMs = if (snapshot.updatedAtMs > 0L) snapshot.updatedAtMs else task.updatedAtMs,
                    disconnectedWhileRunning = false,
                )
            }
        }
        tab.copy(managedTasks = updated)
    }

    private fun updateTab(
        state: TerminalWorkspaceState,
        tabId: String,
        transform: (TerminalTabSession) -> TerminalTabSession,
    ): TerminalWorkspaceState {
        if (state.tabs.none { it.tabId == tabId }) return state
        return state.copy(
            tabs = state.tabs.map { tab ->
                if (tab.tabId == tabId) transform(tab) else tab
            },
        )
    }
}
