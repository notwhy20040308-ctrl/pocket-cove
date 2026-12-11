package com.lumi.agentpocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Capture the mutable wire model's values as the host publishes them. */
internal data class PublishedTurnAccess(
    val sessionId: String, val nativeId: String, val account: String, val nodeId: String,
    val signal: TurnActionRefreshSignal
)

internal fun AgentPocketUiState.captureTurnAccess(): PublishedTurnAccess? = activeSession?.let { session ->
    PublishedTurnAccess(session.id.orEmpty(), session.nativeId.orEmpty(), session.accountRef.orEmpty(), session.nodeId.orEmpty(),
        TurnActionRefreshSignal(
            running = isChatSessionRunning(chatStatus, session.status.orEmpty(), runProgress),
            currentTurnId = currentTurnId, queuedCount = queuedOperations.size, chatLoadedNonce = chatLoadedNonce,
            hasCancelableQueued = queuedOperations.any { it.canCancel != false },
            writable = session.writable, capabilities = session.capabilities.toSet(),
            online = connMeta.online && !offlineDemoMode, platformAgent = session.agent.orEmpty(), chatOpenNonce = chatOpenNonce
        ))
}

/** An opaque reference to the host publication that issued native write authorizations. */
class NativeTurnWritePublication internal constructor(internal val publisher: PocketUiStatePublisher)

private data class NativeTurnAccess(
    val sessionId: String,
    val nativeId: String,
    val account: String,
    val nodeId: String,
    val platformAgent: String,
    val visit: Long,
    val online: Boolean,
    val writable: Boolean,
    val canSend: Boolean
) {
    fun block(sessionId: String, visit: Long, requiresSendCapability: Boolean): RemoteTurnBlock? = when {
        this.sessionId != sessionId || this.visit != visit -> RemoteTurnBlock.EXPIRED
        !online -> RemoteTurnBlock.OFFLINE
        !writable -> RemoteTurnBlock.READ_ONLY
        requiresSendCapability && !canSend -> RemoteTurnBlock.WITHDRAWN
        else -> null
    }

    fun sameSession(other: NativeTurnAccess): Boolean =
        sessionId == other.sessionId &&
            nativeId == other.nativeId &&
            account == other.account &&
            nodeId == other.nodeId &&
            platformAgent.equals(other.platformAgent, ignoreCase = true)
}

private fun PublishedTurnAccess.nativeAccess(): NativeTurnAccess =
    NativeTurnAccess(
        sessionId = sessionId,
        nativeId = nativeId,
        account = account,
        nodeId = nodeId,
        platformAgent = signal.platformAgent.trim(),
        visit = signal.chatOpenNonce,
        online = signal.online,
        writable = signal.writable,
        canSend = "send" in signal.capabilities,
    )

private class NativeTurnObservation(
    val selectedAccess: NativeTurnAccess,
    val policy: RemoteTurnPolicy,
    val target: RemoteTurnTarget,
    val action: RemoteTurnAction
) {
    private var history: PocketModels.ConversationMapData? = null
    private var row: PocketModels.TurnNode? = null
    private var position = -1
    private var rowCount = 0

    fun block(access: NativeTurnAccess?, map: PocketModels.ConversationMapData, refreshIndex: Boolean): RemoteTurnBlock? {
        if (access == null) return RemoteTurnBlock.EXPIRED
        access.block(selectedAccess.sessionId, selectedAccess.visit, policy.requiresSendCapability)?.let { return it }
        if (!selectedAccess.sameSession(access)) return RemoteTurnBlock.CHANGED
        if (map.sessionId != access.sessionId) return RemoteTurnBlock.CHANGED

        // Page changes can move the target. Other publications reread its mutable wire fields at the known position.
        if (refreshIndex || history !== map || rowCount != map.turns.size || map.turns.getOrNull(position) !== row) {
            history = map
            position = policy.findUniqueRowIndex(target, map)
            row = map.turns.getOrNull(position)
            rowCount = map.turns.size
        }
        val current = row?.let(policy::target) ?: return RemoteTurnBlock.CHANGED
        if (!policy.sameWriteIdentity(target, current)) return RemoteTurnBlock.CHANGED
        if (action !in current.authorized) return RemoteTurnBlock.WITHDRAWN
        return null
    }
}

/** Both the revision and target revocations are recorded synchronously when the host publishes. */
@OptIn(kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi::class)
internal class PocketUiStatePublisher private constructor(
    private val backing: MutableStateFlow<AgentPocketUiState>
) : MutableStateFlow<AgentPocketUiState> by backing, PocketUiStateSlices {
    constructor(initial: AgentPocketUiState) : this(MutableStateFlow(initial))

    private val publicationLock = Any()
    private var committedAccess = backing.value.captureTurnAccess()
    private val nativeWrites = java.util.WeakHashMap<RemoteTurnWriteAuthorization, NativeTurnObservation>()

    private var fanOutActive = false
    private var lastBroadcast: AgentPocketUiState
    private var lastDirectoryState: AgentPocketUiState
    private var lastChatStreamState: AgentPocketUiState
    private var lastComposerState: AgentPocketUiState
    private var lastRunProgressState: AgentPocketUiState
    private var lastChromeSettingsState: AgentPocketUiState
    private var lastModalsHubState: AgentPocketUiState

    private val _directorySlice: MutableStateFlow<DirectorySlice>
    private val _chatStreamSlice: MutableStateFlow<ChatStreamSlice>
    private val _composerSlice: MutableStateFlow<ComposerSlice>
    private val _runProgressSlice: MutableStateFlow<RunProgressSlice>
    private val _chromeSettingsSlice: MutableStateFlow<ChromeSettingsSlice>
    private val _modalsHubSlice: MutableStateFlow<ModalsHubSlice>

    override val directorySlice: StateFlow<DirectorySlice>
    override val chatStreamSlice: StateFlow<ChatStreamSlice>
    override val composerSlice: StateFlow<ComposerSlice>
    override val runProgressSlice: StateFlow<RunProgressSlice>
    override val chromeSettingsSlice: StateFlow<ChromeSettingsSlice>
    override val modalsHubSlice: StateFlow<ModalsHubSlice>

    init {
        val initialCommitted = backing.value.copy(nativeTurnWrites = NativeTurnWritePublication(this))
        backing.value = initialCommitted
        lastBroadcast = initialCommitted
        lastDirectoryState = initialCommitted
        lastChatStreamState = initialCommitted
        lastComposerState = initialCommitted
        lastRunProgressState = initialCommitted
        lastChromeSettingsState = initialCommitted
        lastModalsHubState = initialCommitted
        _directorySlice = MutableStateFlow(initialCommitted.toDirectorySlice())
        _chatStreamSlice = MutableStateFlow(initialCommitted.toChatStreamSlice())
        _composerSlice = MutableStateFlow(initialCommitted.toComposerSlice())
        _runProgressSlice = MutableStateFlow(initialCommitted.toRunProgressSlice())
        _chromeSettingsSlice = MutableStateFlow(initialCommitted.toChromeSettingsSlice())
        _modalsHubSlice = MutableStateFlow(initialCommitted.toModalsHubSlice())
        directorySlice = _directorySlice.asStateFlow()
        chatStreamSlice = _chatStreamSlice.asStateFlow()
        composerSlice = _composerSlice.asStateFlow()
        runProgressSlice = _runProgressSlice.asStateFlow()
        chromeSettingsSlice = _chromeSettingsSlice.asStateFlow()
        modalsHubSlice = _modalsHubSlice.asStateFlow()
    }

    override var value: AgentPocketUiState
        get() = backing.value
        set(next) { synchronized(publicationLock) { publish(next) } }

    override fun compareAndSet(expect: AgentPocketUiState, update: AgentPocketUiState): Boolean =
        synchronized(publicationLock) {
            if (backing.value != expect) return@synchronized false
            publish(update)
            true
        }

    override suspend fun emit(value: AgentPocketUiState) { this.value = value }
    override fun tryEmit(value: AgentPocketUiState): Boolean {
        this.value = value
        return true
    }

    fun trackNativeWrite(
        authorization: RemoteTurnWriteAuthorization,
        sessionId: String,
        policy: RemoteTurnPolicy,
        target: RemoteTurnTarget,
        action: RemoteTurnAction
    ): Boolean = synchronized(publicationLock) {
        if (!policy.requiresLiveWriteTracking) return@synchronized false
        val state = backing.value
        val access = committedAccess?.nativeAccess()
        if (access == null || authorization.publisher !== this || authorization.revokedReason != null ||
            access.block(sessionId, authorization.chatOpenNonce, policy.requiresSendCapability) != null ||
            action !in target.authorized
        ) return@synchronized false
        val observation = NativeTurnObservation(access, policy, target, action)
        val reason = observation.block(state.captureTurnAccess()?.nativeAccess(), state.mapData, refreshIndex = true)
        if (reason != null) {
            authorization.revoke(reason)
            return@synchronized false
        }
        nativeWrites[authorization] = observation
        true
    }

    fun stopTrackingNativeWrite(authorization: RemoteTurnWriteAuthorization) {
        synchronized(publicationLock) { nativeWrites.remove(authorization) }
    }

    /**
     * Hot-path publisher for ~16ms streaming `mapData` deltas where `chatStatus` is already `"streaming"`
     * and only [AgentPocketUiState.mapData] changes.
     *
     * Runs [buildNextMapData] outside [publicationLock] (matching `StateFlow.update` CAS semantics),
     * skips [captureTurnAccess] allocations and the 5 unrelated slice diff predicates, and emits ONLY
     * [_chatStreamSlice] while still running live remote-turn [nativeWrites] revocation checks faithfully.
     * Falls back to full [publish] if `chatStatus` is not yet `"streaming"` or if reentrant publishing
     * occurs during emission.
     */
    internal fun publishStreamMapDelta(
        buildNextMapData: (AgentPocketUiState) -> PocketModels.ConversationMapData?,
    ) {
        while (true) {
            val prevValue = backing.value
            val nextMapData = buildNextMapData(prevValue) ?: return
            if (compareAndSetStreamMapDelta(prevValue, nextMapData)) {
                return
            }
        }
    }

    private fun compareAndSetStreamMapDelta(
        expect: AgentPocketUiState,
        nextMapData: PocketModels.ConversationMapData,
    ): Boolean = synchronized(publicationLock) {
        val previous = backing.value
        if (previous !== expect && previous != expect) return@synchronized false
        if (previous.chatStatus != "streaming") {
            publish(previous.copy(mapData = nextMapData, chatStatus = "streaming"))
            return@synchronized true
        }
        val publication = evaluateNativeWrites(
            nativeAccess = committedAccess?.nativeAccess(),
            mapData = nextMapData,
            refreshIndex = nextMapData === previous.mapData,
            previousPublication = previous.nativeTurnWrites,
        )
        if (nextMapData === previous.mapData && publication === previous.nativeTurnWrites) {
            return@synchronized true
        }
        val committed = if (previous.nativeTurnWrites === publication) {
            previous.copy(mapData = nextMapData)
        } else {
            previous.copy(mapData = nextMapData, nativeTurnWrites = publication)
        }
        backing.value = committed
        emitChatStreamSliceFastPath(previous = previous, committed = committed)
        true
    }

    private fun evaluateNativeWrites(
        nativeAccess: NativeTurnAccess?,
        mapData: PocketModels.ConversationMapData,
        refreshIndex: Boolean,
        previousPublication: NativeTurnWritePublication?,
    ): NativeTurnWritePublication? {
        if (nativeWrites.isEmpty()) return previousPublication
        var nativeWriteRevoked = false
        val active = nativeWrites.entries.iterator()
        while (active.hasNext()) {
            val (authorization, observation) = active.next()
            if (authorization.revokedReason != null) {
                active.remove()
                continue
            }
            val reason = observation.block(nativeAccess, mapData, refreshIndex = refreshIndex)
            if (reason != null) {
                authorization.revoke(reason)
                active.remove()
                nativeWriteRevoked = true
            }
        }
        return if (nativeWriteRevoked) NativeTurnWritePublication(this) else previousPublication
    }

    private fun publish(next: AgentPocketUiState) {
        val previous = backing.value
        val access = next.captureTurnAccess()
        val revision = if (committedAccess == access) previous.turnWriteRevision else previous.turnWriteRevision + 1
        val publication = evaluateNativeWrites(
            nativeAccess = access?.nativeAccess(),
            mapData = next.mapData,
            refreshIndex = next === previous || next.chatLoadedNonce != previous.chatLoadedNonce,
            previousPublication = previous.nativeTurnWrites,
        )
        // Update the committed baseline before the flow can resume a reentrant publisher.
        committedAccess = access
        val committed = if (next.turnWriteRevision == revision && next.nativeTurnWrites === publication) next
            else next.copy(turnWriteRevision = revision, nativeTurnWrites = publication)
        backing.value = committed
        fanOutSlices()
    }

    private fun emitChatStreamSliceFastPath(
        previous: AgentPocketUiState,
        committed: AgentPocketUiState,
    ) {
        if (fanOutActive) return
        if (backing.value !== committed || lastBroadcast !== previous) {
            fanOutSlices()
            return
        }
        fanOutActive = true
        try {
            lastDirectoryState = committed
            lastChatStreamState = committed
            lastComposerState = committed
            lastRunProgressState = committed
            lastChromeSettingsState = committed
            lastModalsHubState = committed
            _chatStreamSlice.value = _chatStreamSlice.value.copy(
                mapData = committed.mapData,
                nativeTurnWrites = committed.nativeTurnWrites,
            )
            if (backing.value === committed) {
                lastBroadcast = committed
                return
            }
        } finally {
            fanOutActive = false
        }
        fanOutSlices()
    }

    private fun fanOutSlices() {
        if (fanOutActive) return
        fanOutActive = true
        try {
            while (true) {
                val target = backing.value
                if (target === lastBroadcast) break

                if (directoryFieldsChanged(lastDirectoryState, target)) {
                    lastDirectoryState = target
                    _directorySlice.value = target.toDirectorySlice()
                    if (backing.value !== target) continue
                } else {
                    lastDirectoryState = target
                }

                if (chatStreamFieldsChanged(lastChatStreamState, target)) {
                    lastChatStreamState = target
                    _chatStreamSlice.value = target.toChatStreamSlice()
                    if (backing.value !== target) continue
                } else {
                    lastChatStreamState = target
                }

                if (composerFieldsChanged(lastComposerState, target)) {
                    lastComposerState = target
                    _composerSlice.value = target.toComposerSlice()
                    if (backing.value !== target) continue
                } else {
                    lastComposerState = target
                }

                if (runProgressFieldsChanged(lastRunProgressState, target)) {
                    lastRunProgressState = target
                    _runProgressSlice.value = target.toRunProgressSlice()
                    if (backing.value !== target) continue
                } else {
                    lastRunProgressState = target
                }

                if (chromeSettingsFieldsChanged(lastChromeSettingsState, target)) {
                    lastChromeSettingsState = target
                    _chromeSettingsSlice.value = target.toChromeSettingsSlice()
                    if (backing.value !== target) continue
                } else {
                    lastChromeSettingsState = target
                }

                if (modalsHubFieldsChanged(lastModalsHubState, target)) {
                    lastModalsHubState = target
                    _modalsHubSlice.value = target.toModalsHubSlice()
                    if (backing.value !== target) continue
                } else {
                    lastModalsHubState = target
                }

                if (backing.value === target) {
                    lastBroadcast = target
                    break
                }
            }
        } finally {
            fanOutActive = false
        }
    }
}
