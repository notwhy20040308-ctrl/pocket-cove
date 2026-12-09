package com.lumi.agentpocket

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lumi.agentpocket.R
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Root coordinator ViewModel delegating domain logic to focused controllers:
 * - [WorkbenchDirectoryController] (sessions, projects, workspaces, account/context telemetry)
 * - [SessionHistoryController] (chat open/close, history pagination, SSE stream, cache)
 * - [SessionSendController] (drafts, queue/steer send, turn edit, receipts, stop)
 * - [AttachmentController] (attachment picking, chunked upload, retry)
 * - [SessionAuxController] (model settings, outline, tool trace, heatmap, metrics, health)
 * - [AppUpdateController] (signed OTA APK/delta updates & signed UI hot-config)
 * - [FridgeController] (FridgeLedger state, offline queue & capabilities sync)
 */
class AgentPocketViewModel private constructor(
    app: Application,
    private val workbench: AgentPocketViewModel?,
    explicitHostId: String? = null,
    private val ownedScope: CoroutineScope? = null,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, null, null, null)

    internal companion object {
        internal fun createForHost(app: Application, hostId: String): AgentPocketViewModel =
            AgentPocketViewModel(
                app = app,
                workbench = null,
                explicitHostId = hostId,
                ownedScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            )
    }

    private val runtimeScope: kotlinx.coroutines.CoroutineScope = workbench?.runtimeScope ?: ownedScope ?: viewModelScope
    private val pooledReleased = AtomicBoolean(false)
    private val draftMemory: SessionDraftMemory = workbench?.draftMemory ?: SessionDraftMemory()
    private var secondaryRuntime: AgentPocketViewModel? = null
    private var secondaryVisit: Any? = null

    internal fun secondaryChatRuntime(): AgentPocketViewModel =
        secondaryRuntime ?: AgentPocketViewModel(getApplication<Application>(), this, store.hostId, null).also { secondaryRuntime = it }

    internal fun mountSecondaryChat(visit: Any, session: PocketModels.SessionItem) {
        check(workbench != null)
        secondaryVisit = visit
        syncWorkbenchChatContext(workbench.state.value)
        history.setForeground(workbench.history.isForegroundEligibleForStream())
        openChat(session)
    }

    internal fun leaveSecondaryChat(visit: Any) {
        if (secondaryVisit !== visit) return
        secondaryVisit = null
        chatNavigation.closeChatToHome()
    }

    internal fun syncWorkbenchChatContext(source: AgentPocketUiState) {
        workbench?.let { directory.rawSessions = it.directory.rawSessions }
        _state.update { current ->
            current.copy(
                sessions = source.sessions,
                directoryAccounts = source.directoryAccounts,
                platformDescriptors = source.platformDescriptors,
                connMeta = source.connMeta,
                nightMode = source.nightMode,
                themePalette = source.themePalette,
                streamPacePreset = source.streamPacePreset,
                edgeHandleLeft = source.edgeHandleLeft,
                appUpdate = source.appUpdate,
                xmlTagRules = source.xmlTagRules,
                offlineDemoMode = source.offlineDemoMode,
                fixtureScenario = source.fixtureScenario,
            )
        }
    }

    internal fun backFromSecondaryChat(): Boolean = chatNavigation.backToPreviousChat()

    private val appContext = app.applicationContext
    val store: PocketStore = workbench?.store ?: if (explicitHostId != null) PocketStore(appContext, explicitHostId) else PocketStore(appContext)
    internal val turnOperations: SessionTurnOperationStore = workbench?.turnOperations ?: SessionTurnOperationStore()
    internal fun turnOperationKey(session: PocketModels.SessionItem) = SessionTurnOperationStore.Key(
        store.hostId, readerCredentialScope(store), session.id, session.accountRef.orEmpty()
    )
    internal val hosts: PairedHostRegistry = workbench?.hosts ?: PairedHostRegistry(appContext)
    private val _hostIndex = MutableStateFlow(hosts.index())
    internal val hostIndex: StateFlow<HostIndex> = _hostIndex.asStateFlow()

    internal suspend fun pairHost(payload: AgentPocketPairingPayload): String {
        initReady.await()
        val id = withContext(Dispatchers.IO) { hosts.pair(payload) }
        _hostIndex.value = hosts.index()
        leaveHost()
        return id
    }

    internal fun updateHostIdentity(hostId: String, shortLabel: String, alias: String) {
        _hostIndex.value = hosts.updateIdentity(hostId, shortLabel, alias)
    }

    internal fun setHostLiveWatch(hostId: String, enabled: Boolean) {
        _hostIndex.value = hosts.setLiveWatch(hostId, enabled)
    }

    internal fun updateHostSyncWindows(hostId: String, hotDays: Int, warmDays: Int) {
        _hostIndex.value = hosts.updateSyncWindows(hostId, hotDays, warmDays)
        if (hostId == store.hostId) {
            directory.resetProgressiveWindowAndRefresh()
        }
    }

    internal fun removeHost(hostId: String): Boolean {
        val wasActive = hostId == store.hostId
        if (wasActive) leaveHost()
        _hostIndex.value = hosts.remove(hostId)
        return wasActive
    }

    internal fun syncActiveHostSummary(
        online: Boolean,
        rttMs: Long,
        runningCount: Int,
        pendingCount: Int,
        gatewayId: String = ""
    ) {
        val current = _hostIndex.value.activeEntry()
        if (current.hostId != store.hostId) return
        val gw = gatewayId.ifBlank { PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store)) }
        if (current.online == online &&
            (rttMs < 0L || current.lastRttMs == rttMs) &&
            current.runningCount == runningCount &&
            current.pendingCount == pendingCount &&
            (gw.isEmpty() || current.gatewayId == gw)
        ) return
        _hostIndex.value = hosts.observeSummary(
            id = store.hostId,
            online = online,
            rttMs = rttMs,
            runningCount = runningCount,
            pendingCount = pendingCount,
            gatewayId = gw
        )
    }

    internal fun leaveHost() {
        explicitPairingTriggered.set(true)
        directory.bumpConnectionGeneration()
        stopStream()
        secondaryRuntime?.history?.stopStream()
    }

    internal fun suspendForHostSwitch() {
        setAppForeground(false)
        pendingInteractions.pause()
        stopStream()
        secondaryRuntime?.history?.stopStream()
    }

    internal fun resumeAfterHostSwitch(
        latestIndex: HostIndex,
        toastMessage: String? = null,
        triggerRefresh: Boolean = true,
    ) {
        _hostIndex.value = latestIndex
        setAppForeground(true)
        pendingInteractions.resume()
        resumeStreamIfActive()
        directory.reloadCachedDirectoryIfNewer()
        if (triggerRefresh) {
            refreshSessionsAndTimeline()
        }
        if (!toastMessage.isNullOrBlank()) {
            showToast(toastMessage)
        }
    }

    internal fun syncHostIndexFromPool(latestIndex: HostIndex) {
        _hostIndex.value = latestIndex
    }

    internal fun onHostSyncWindowsUpdated() {
        directory.resetProgressiveWindowAndRefresh()
    }

    internal fun reloadPrewarmedDirectory() {
        directory.reloadCachedDirectoryIfNewer()
    }

    internal fun releasePooledRuntime() {
        if (!pooledReleased.compareAndSet(false, true)) return
        secondaryRuntime?.history?.stopStream()
        pendingInteractions.close()
        stopStream()
        ownedScope?.cancel()
        store.close()
    }
    private val appearanceMirror = runCatching {
        appContext.getSharedPreferences(APPEARANCE_MIRROR_PREFS, Context.MODE_PRIVATE)
    }.getOrNull()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val prefDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val initReady = CompletableDeferred<Unit>()
    private val explicitPairingTriggered = AtomicBoolean(false)
    private val userModifiedPrefs = Collections.synchronizedSet(HashSet<String>())

    private val _state = PocketUiStatePublisher(buildInitialFirstFrameState(app, appearanceMirror)).also {
        if (workbench == null) GoalDismissalStore.hydrate(appContext)
    }
    val state: StateFlow<AgentPocketUiState> = _state.asStateFlow()
    internal val slices: PocketUiStateSlices get() = _state
    internal val directorySlice: StateFlow<DirectorySlice> get() = _state.directorySlice
    internal val chatStreamSlice: StateFlow<ChatStreamSlice> get() = _state.chatStreamSlice
    internal val composerSlice: StateFlow<ComposerSlice> get() = _state.composerSlice
    internal val runProgressSlice: StateFlow<RunProgressSlice> get() = _state.runProgressSlice
    internal val chromeSettingsSlice: StateFlow<ChromeSettingsSlice> get() = _state.chromeSettingsSlice
    internal val modalsHubSlice: StateFlow<ModalsHubSlice> get() = _state.modalsHubSlice

    private fun filteredStateSlice(
        areEquivalent: (AgentPocketUiState, AgentPocketUiState) -> Boolean,
    ): StateFlow<AgentPocketUiState> {
        val seed = _state.value
        return state
            .distinctUntilChanged(areEquivalent)
            .stateIn(runtimeScope, SharingStarted.Eagerly, seed)
    }

    internal val homeCenterSlice: StateFlow<AgentPocketUiState> by lazy {
        filteredStateSlice { prev, next -> !homeCenterFieldsChanged(prev, next) }
    }

    internal val settingsOverlaySlice: StateFlow<AgentPocketUiState> by lazy {
        filteredStateSlice { prev, next -> !settingsOverlayFieldsChanged(prev, next) }
    }

    internal val dialogsSlice: StateFlow<AgentPocketUiState> by lazy {
        filteredStateSlice { prev, next -> !dialogsFieldsChanged(prev, next) }
    }

    internal val telemetryDialogSlice: StateFlow<AgentPocketUiState> by lazy {
        filteredStateSlice { prev, next -> !telemetryDialogFieldsChanged(prev, next) }
    }

    internal val handoffDraftSlice: StateFlow<AgentPocketUiState> by lazy {
        filteredStateSlice { prev, next -> !handoffDraftFieldsChanged(prev, next) }
    }

    val pendingInteractions: PendingInteractionsController = workbench?.pendingInteractions ?: phonePendingInteractions(appContext, store, runtimeScope)

    private val updates: AppUpdateController = workbench?.updates ?: AppUpdateController(appContext, store, runtimeScope, _state, ::showToast)
    private val fridge: FridgeController = workbench?.fridge ?: FridgeController(appContext, store, runtimeScope, _state, ::showToast)
    private val attachments = AttachmentController(appContext, store, runtimeScope, _state, ::showToast)
    private val backlog: BacklogController = workbench?.backlog ?: BacklogController(appContext, store, runtimeScope, _state, ::showToast)
    private val architecture: ArchitectureController = workbench?.architecture ?: ArchitectureController(appContext, store, runtimeScope, _state, ::showToast)
    private val aiStudio: AiStudioController = workbench?.aiStudio ?: AiStudioController(appContext, store, runtimeScope, ::showToast)

    private var auxRef: SessionAuxController? = null
    private var historyRef: SessionHistoryController? = null
    private var slashCommandsRef: SlashCommandController? = null
    private var richMediaClientRef: RichMediaClient? = null
    private val offlineDemoEntitySeq = AtomicInteger(300)

    private val directory = WorkbenchDirectoryController(
        appContext = appContext,
        store = store,
        scope = runtimeScope,
        state = _state,
        showToast = ::showToast,
        onOpenChat = { openChat(it) },
        onCloseChat = { closeChat() },
        onCheckAutoUpdate = { updates.checkIfDue(60_000L) },
        onConnectionReset = {
            pendingInteractions.connectionChanged()
            slashCommandsRef?.onConnectionChanged()
            historyRef?.onConnectionChanged()
            secondaryRuntime?.onWorkbenchConnectionChanged()
            auxRef?.roundUsage?.connectionChanged()
        },
        onCacheGatewayChanged = {
            pendingInteractions.connectionChanged()
            withContext(Dispatchers.Main.immediate) {
                auxRef?.clearTelemetryCache()
                auxRef?.roundUsage?.connectionChanged()
            }
            withContext(Dispatchers.IO) {
                richMediaClientRef?.clearAll()
                _state.update { it.copy(richMediaCacheUsedBytes = 0L) }
            }
        },
        onDirectoryRefreshed = { sessions -> historyRef?.onDirectoryRefreshed(sessions) }
    )

    internal val slashCommands = SlashCommandController(
        appContext,
        store,
        runtimeScope,
        directory::connectionScopeId,
        ::fetchSessionOutline,
        onOfflineDemoExecute = ::handleOfflineDemoSlashExecute
    ).also { slashCommandsRef = it }

    internal val richMediaCache: RichMediaCache = workbench?.richMediaCache ?: RichMediaCache(
        rootDir = if (store.hostId == HostIndex.DEFAULT) persistentRichMediaRoot(appContext.noBackupFilesDir, appContext.cacheDir)
            else File(appContext.noBackupFilesDir, "paired-hosts/" + store.hostId + "/rich_media_v1"),
        initialQuotaBytes = RichMediaCacheQuota.parse("192").bytes
    )

    internal val richMediaClient: RichMediaClient = workbench?.richMediaClient ?: RichMediaClient(
        cache = richMediaCache,
        transport = PocketHttpRichMediaTransport(appContext, store),
        authScopeProvider = { AttachmentDedupCache.sha256Hex((PocketHttp.activeAppKey(store) + "\u0000" + store.get("relay_invite", "")).encodeToByteArray()) },
        scopeProvider = { directory.connectionScopeId() },
        onSourceMessageRefresh = { sid, refKey ->
            historyRef?.refreshSourceMessageOnceForMedia(sid, refKey) == true ||
                secondaryRuntime?.historyRef?.refreshSourceMessageOnceForMedia(sid, refKey) == true
        }
    ).also { richMediaClientRef = it }

    private val aux = SessionAuxController(
        appContext = appContext,
        store = store,
        scope = runtimeScope,
        state = _state,
        showToast = ::showToast,
        connectionGenerationProvider = { directory.currentConnectionGeneration() },
        connectionScopeProvider = {
            val auth = java.security.MessageDigest.getInstance("SHA-256")
                .digest(PocketHttp.activeAppKey(store).encodeToByteArray()).joinToString("") { "%02x".format(it) }
            "${directory.connectionScopeId()}:$auth"
        }
    ).also { auxRef = it }

    internal val sessionRoundUsage get() = aux.roundUsage

    private val history: SessionHistoryController
    private val sender: SessionSendController
    private val preferences: PocketPreferences
    private val sessions: PocketSessionLifecycle
    private val demo: PocketOfflineDemo
    private val studioSettings: PocketStudioSettings
    private val chatNavigation: PocketChatNavigation
    private val hubActions: PocketProjectHubActions
    private val handoffs: PocketHandoffActions

    init {
        history = SessionHistoryController(
            appContext = appContext,
            store = store,
            scope = runtimeScope,
            state = _state,
            directory = directory,
            updates = updates,
            aux = aux,
            showToast = ::showToast,
            loadDraft = { sender.loadDraft(it) },
            onObservedSubmission = { sid, op -> sender.reconcileObservedSubmission(sid, op) },
            persistWorkbenchActiveSession = workbench == null,
            refreshWorkbenchAfterStreamRecovery = { workbench?.refreshWorkbenchStatus() ?: refreshWorkbenchStatus() },
            onFailedSubmission = { sid, op -> sender.reconcileFailedSubmission(sid, op) },
            onStaleUncertainReceipt = { sid, op -> sender.reconcileStaleUncertainReceipt(sid, op) },
        ).also { historyRef = it }
        sender = SessionSendController(
            appContext = appContext,
            store = store,
            scope = runtimeScope,
            state = _state,
            history = history,
            directory = directory,
            showToast = ::showToast,
            onOpenChat = { openChat(it) },
            draftMemory = draftMemory,
            workbenchState = workbench?._state,
        )

        chatNavigation = PocketChatNavigation(
            appContext, store, _state, runtimeScope, directory, history, backlog, ::showToast,
            onWorkbenchExit = workbench == null,
            canEnterChat = { session -> workbench?.state?.value?.activeSession?.id != session.id },
            beforeEnterChat = { session ->
                secondaryRuntime?.yieldActiveSession(session.id)
            },
        )
        preferences = PocketPreferences(
            appContext, store, _state, runtimeScope, prefDispatcher, userModifiedPrefs,
            appearanceMirror, richMediaCache, richMediaClient, ::showToast,
        )
        sessions = PocketSessionLifecycle(
            appContext, store, _state, runtimeScope, directory, history, backlog,
            offlineDemoEntitySeq, ::openChat, ::closeChatToHome, ::showToast,
        )
        demo = PocketOfflineDemo(
            appContext, store, _state, runtimeScope, prefDispatcher, history, sender,
            slashCommands, directory, pendingInteractions, offlineDemoEntitySeq,
            chatNavigation::enterChat, ::showToast,
        )
        studioSettings = PocketStudioSettings(
            _state, aiStudio, ::fetchSessionMapAndLatest,
        )
        hubActions = PocketProjectHubActions(
            appContext = appContext,
            state = _state,
            backlog = backlog,
            offlineDemoEntitySeq = offlineDemoEntitySeq,
            showToast = ::showToast,
        )

        handoffs = PocketHandoffActions(
            appContext = appContext,
            state = _state,
            store = store,
            sender = sender,
            findOrBuildSessionItem = ::findOrBuildSessionItem,
            openChat = ::openChat,
            closeChat = ::closeChat,
        )

        if (workbench == null) startColdHydration(
            app = app,
            scope = runtimeScope,
            state = _state,
            store = store,
            updates = updates,
            sender = sender,
            directory = directory,
            aux = aux,
            backlog = backlog,
            architecture = architecture,
            richMediaCache = richMediaCache,
            appearanceMirror = appearanceMirror,
            userModifiedPrefs = userModifiedPrefs,
            initReady = initReady,
            pairingTriggered = explicitPairingTriggered::get,
        ) { generation, savedActiveSid, cachedSessions ->
            AppUpdateCheckJob.schedule(appContext)
            refreshFridgeLocal()
            syncFridge()
            val pairedOrReset = explicitPairingTriggered.get() || directory.accountConnectionGeneration != generation
            if (!pairedOrReset) refreshSessionsAndTimeline()
            aux.prewarmUsageHeatmapIfDue()
            checkAppUpdate(manual = false)
            if (!pairedOrReset && savedActiveSid.isNotEmpty() && _state.value.activeSession == null) {
                cachedSessions.firstOrNull { it.id == savedActiveSid }?.let { openChat(it) }
            }
        }
    }

    private fun yieldActiveSession(sessionId: String) {
        if (_state.value.activeSession?.id != sessionId) return
        if (!backFromSecondaryChat() || _state.value.activeSession?.id == sessionId) {
            chatNavigation.closeChatToHome()
        }
    }

    private fun onWorkbenchConnectionChanged() {
        directory.bumpConnectionGeneration()
        slashCommands.onConnectionChanged()
        aux.roundUsage.connectionChanged()
        if (secondaryVisit != null) history.onConnectionChanged()
    }

    override fun onCleared() {
        releasePooledRuntime()
        super.onCleared()
    }

    // ---- Preferences & Navigation ----
    fun saveHeroId(id: String) = preferences.saveHeroId(id)
    fun consumeToast() { _state.update { it.copy(toastMessage = null) } }
    fun showToast(msg: String) {
        if (workbench != null) workbench.showToast(msg)
        else _state.update { it.copy(toastMessage = msg) }
    }
    fun toggleNightMode() = preferences.toggleNightMode()
    fun cycleDayPalette() = preferences.cycleDayPalette()
    fun setActiveSkin(skinId: String) = preferences.setActiveSkin(skinId)
    fun setPaperJournal(enabled: Boolean) = preferences.setPaperJournal(enabled)
    fun setTheme(night: Boolean, palette: String = _state.value.themePalette) = preferences.setTheme(night, palette)
    fun setStreamPacePreset(preset: StreamingRenderPacer.PacePreset) = preferences.setStreamPacePreset(preset)
    fun setEdgeHandleLeft(left: Boolean) = preferences.setEdgeHandleLeft(left)
    fun setRichMediaCacheQuota(quotaMb: Int) = preferences.setRichMediaCacheQuota(quotaMb)
    fun setSessionCacheRetention(days: Int) = preferences.setSessionCacheRetention(days)
    fun clearRichMediaCache() = preferences.clearRichMediaCache()
    fun refreshRichMediaCacheUsage() = preferences.refreshRichMediaCacheUsage()
    fun cycleStreamPacePreset() = preferences.cycleStreamPacePreset()
    fun jumpToLumiSession() {
        val lumi = _state.value.sessions.firstOrNull { it.agent == "lumi" }
        if (lumi != null) {
            openChat(lumi)
        } else {
            setPerspective("platform")
            saveHeroId("plat:lumi")
            showToast(appContext.localizedString(R.string.vm_toast_switched_lumi))
        }
    }

    fun switchMainTab(tab: String) {
        if (_state.value.activeSession != null) closeChatToHome()
        if (tab == "fridge") {
            openFridgeSheet()
        } else {
            _state.update { it.copy(mainTab = tab, fridgeSheetOpen = false) }
            refreshSessionsAndTimeline()
        }
    }

    fun setPerspective(p: String) {
        if (p == "fridge") {
            openFridgeSheet()
            return
        }
        _state.update { it.copy(perspective = p, lastHomePerspective = p, fridgeSheetOpen = false) }
        if (p == "platform" && !_state.value.offlineDemoMode) {
            backlog.refreshIfStale(minIntervalMs = 3_000L, silent = true)
        }
    }

    fun setPlatformFilter(platform: String) { _state.update { it.copy(platformFilter = platform) } }
    fun toggleBubbleCanvas() = preferences.toggleBubbleCanvas()
    fun toggleMapMode() = preferences.toggleMapMode()
    fun setLandscapeMap(landscape: Boolean) { _state.update { it.copy(landscapeMap = landscape) } }

    // ---- Workbench Directory & Lifecycle ----
    fun refreshWorkspaces() = sessions.refreshWorkspaces()
    fun createSession(
        agent: String,
        cwd: String,
        title: String,
        initialMessage: String,
        onSuccess: (PocketModels.SessionItem) -> Unit,
        onError: (String) -> Unit,
        approvalPolicy: String = "",
        sandbox: String = ""
    ) = sessions.createSession(agent, cwd, title, initialMessage, onSuccess, onError, approvalPolicy, sandbox)

    fun refreshChatPin() = directory.refreshChatPin()
    fun setSessionPin(id: String, pinned: Boolean) = sessions.setSessionPin(id, pinned)
    fun archiveSession(session: PocketModels.SessionItem) = sessions.archiveSession(session)
    fun renameActiveSession(alias: String) {
        directory.renameActiveSession(alias)
        val row = _state.value.activeSession ?: return
        workbench?._state?.update { current ->
            current.copy(sessions = current.sessions.map { if (it.id == row.id) row else it })
        }
    }
    fun setFixtureScenario(scenario: WorkbenchModels.FixtureScenario) = directory.setFixtureScenario(scenario)
    fun enterOfflineDemo() = demo.enterOfflineDemo()
    fun resetOfflineDemo() = demo.resetOfflineDemo()
    fun exitOfflineDemo() = demo.exitOfflineDemo()
    fun refreshSessionsAndTimeline() {
        if (_state.value.offlineDemoMode) return
        directory.refreshDirectory(includeTimeline = true)
        backlog.refreshIfStale(minIntervalMs = 2_000L, silent = true)
    }
    fun loadMoreSessions() = directory.loadMoreSessions()
    fun searchSessions(query: String) = directory.searchSessions(query)
    fun refreshWorkbenchStatus() = directory.refreshDirectory(includeTimeline = false)
    fun findSessionItem(sid: String): PocketModels.SessionItem? = directory.findSessionItem(sid)
    fun findOrBuildSessionItem(sid: String): PocketModels.SessionItem? = directory.findOrBuildSessionItem(sid)
    fun selectProject(id: String?) = directory.selectProject(id)
    fun changeSessionProject(sid: String, action: String, id: String?) {
        directory.findSessionItem(sid)?.let { directory.changeSessionProject(it, action, id) }
    }
    fun sessionsForProject(group: TimelineModel.ProjectGroup, agentFilter: String? = null) = directory.sessionsForProject(group, agentFilter)
    fun fetchCandidateStatusIfCapable(targetSession: PocketModels.SessionItem? = null) = directory.fetchCandidateStatusIfCapable(targetSession)
    fun saveConnection(
        mode: String,
        pubUrl: String,
        lanUrl: String,
        relayUrl: String,
        relayInvite: String,
        appKey: String? = null
    ) = directory.saveConnection(mode, pubUrl, lanUrl, relayUrl, relayInvite, appKey)

    // ---- Chat History & Stream ----
    internal fun openSessionReference(sourceId: String, targetId: String, reading: ReadingAnchor?) =
        if (workbench?.state?.value?.activeSession?.id != targetId) {
            chatNavigation.openSessionReference(sourceId, targetId, reading)
        } else Unit
    internal fun takeReferenceReading(id: String?) = chatNavigation.takeReferenceReading(id)
    fun openChat(session: PocketModels.SessionItem) {
        if (workbench?.state?.value?.activeSession?.id == session.id) return
        chatNavigation.openChat(session)
    }
    internal fun openNestedChat(target: PocketModels.SessionItem, reading: ReadingAnchor? = null) {
        if (workbench?.state?.value?.activeSession?.id != target.id) chatNavigation.openNestedChat(target, reading)
    }
    fun closeChat() = chatNavigation.closeChat()
    fun closeChatToHome() = chatNavigation.closeChatToHome()
    fun loadMessagesAround(messageId: String, onLoaded: (Boolean) -> Unit = {}) = history.loadMessagesAround(messageId, onLoaded)
    fun fetchSessionMapAndLatest(sid: String) = history.fetchSessionMapAndLatest(sid)
    fun refreshSessionSendState(sid: String) = history.refreshSessionSendState(sid)
    fun loadOlderMessages() = history.loadOlderMessages()
    fun searchSessionMessages(query: String, forceImmediate: Boolean = false) = history.searchSessionMessages(query, forceImmediate)
    fun setAppForeground(foreground: Boolean) {
        sessions.setAppForeground(foreground)
        secondaryRuntime?.history?.setForeground(foreground)
    }
    fun resumeStreamIfActive() {
        sessions.resumeStreamIfActive()
        secondaryRuntime?.takeIf { it.secondaryVisit != null }?.history?.resumeStreamIfActive()
    }
    fun stopStream() = history.stopStream()

    // ---- Drafts, Messaging & Operations ----
    fun updateActiveDraft(newText: String) = sender.updateActiveDraft(newText)
    fun clearSteerConflict() = sender.clearSteerConflict()
    private val themeDeliveries: ThemeDeliveries = workbench?.themeDeliveries ?: ThemeDeliveries()

    internal fun submitThemeMessage(text: String, mode: String, operationId: String) =
        themeDeliveries.once(operationId) { sender.sendMessage(text, mode, operationId = operationId) }

    fun sendMessage(rawText: String, mode: String = "queue", explicitExpectedTurnId: String? = null): Boolean =
        sender.sendMessage(rawText, mode, explicitExpectedTurnId)
    fun editTurnAndResend(messageId: String, rawText: String): Boolean = sender.editTurnAndResend(messageId, rawText)
    fun pollOperationReceipt(operationId: String) = sender.pollOperationReceipt(operationId)
    fun cancelQueuedOperation(operationId: String) = sender.cancelQueuedOperation(operationId)
    fun promoteQueuedOperation(item: QueuedOperationItem) = sender.promoteQueuedOperation(item)
    fun cancelQueuedOnly(item: QueuedOperationItem) = sender.cancelQueuedOnly(item)
    fun pauseAndEditLastInput(
        queuedOperationId: String?,
        fallbackText: String,
        onRestored: (String) -> Unit = {}
    ) = sender.pauseAndEditLastInput(queuedOperationId, fallbackText, onRestored)
    fun skipPendingOperation(operationId: String) = sender.skipPendingOperation(operationId)
    fun retryFailedSend(operationId: String) = sender.retryFailedOperation(operationId)
    fun dismissFailedSend(operationId: String) = sender.dismissFailedOperation(operationId)
    fun stopActiveSession() = demo.stopActiveSession()
    fun clearActiveSessionGoal() = sender.clearActiveSessionGoal()

    // ---- Attachments ----
    fun pickAttachment(uri: Uri, preferImage: Boolean) = attachments.pickAttachment(uri, preferImage)
    fun retryAttachment(localId: String) = attachments.retryAttachment(localId)
    fun removeAttachment(localId: String) = attachments.removeAttachment(localId)

    // ---- Model Settings, Outline, Heatmap, Trace, Metrics & Health ----
    fun fetchUsageHeatmap(days: Int = 28) = aux.fetchUsageHeatmap(days)
    fun fetchUsageRecap(period: String = _state.value.usageRecapPeriod, key: String? = null, refresh: Boolean = false) =
        aux.fetchUsageRecap(period, key, refresh)
    fun fetchSessionTelemetry(agentScope: String = _state.value.sessionTelemetryAgentScope, forceRefresh: Boolean = false) =
        aux.fetchSessionTelemetry(agentScope, forceRefresh)
    fun loadMoreTelemetrySteps() = aux.loadMoreTelemetrySteps()
    fun fetchModelSettings(targetSid: String? = null) = aux.fetchModelSettings(targetSid)
    fun saveModelSettings(modelId: String, thinking: String, onDone: (Boolean) -> Unit = {}) = aux.saveModelSettings(modelId, thinking, onDone)
    fun fetchSessionOutline() = aux.fetchSessionOutline()
    internal fun fetchToolTrace(turnId: String, onLoaded: (TurnProcessDetail) -> Unit) = aux.fetchToolTrace(turnId, onLoaded)
    fun fetchMetrics(onResult: (String) -> Unit) {
        if (_state.value.offlineDemoMode) {
            onResult(OfflineDemoPackRepository.demoMetricsSummary(appContext))
            return
        }
        aux.fetchMetrics(onResult)
    }

    val reconnecting: StateFlow<Boolean> get() = sessions.reconnecting
    fun preferFasterConnection(
        networkRecovered: Boolean = false,
        fromForegroundResume: Boolean = false,
    ) = sessions.preferFasterConnection(
        networkRecovered = networkRecovered,
        fromForegroundResume = fromForegroundResume,
    )
    suspend fun tryImmediateOfflineRecovery(): Boolean = sessions.tryImmediateOfflineRecovery()
    fun probeHealth(onResult: (ConnectionProbe) -> Unit) = sessions.probeHealth(onResult)
    fun forceReconnectAndRefresh(onDone: ((ConnectionProbe) -> Unit)? = null) = sessions.forceReconnectAndRefresh(onDone)

    // ---- Signed OTA Updates ----
    fun checkAppUpdate(manual: Boolean = false) = updates.checkAppUpdate(manual)
    fun dismissUpdateBanner(versionCode: Long) = updates.dismissBanner(versionCode)
    fun downloadAndInstallUpdate() = updates.downloadAndInstall()
    fun openInstallPermissionSettings() = updates.openInstallPermissionSettings()

    // ---- FridgeLedger ----
    fun openFridgeSheet() = fridge.openSheet()
    fun closeFridgeSheet() = fridge.closeSheet()
    fun setFridgeSubTab(t: String) = fridge.setSubTab(t)
    fun setFridgeFilter(f: String) = fridge.setFilter(f)
    fun setFridgeQuery(q: String) = fridge.setQuery(q)
    fun refreshFridgeLocal() = fridge.refreshLocal()
    fun syncFridge() = fridge.sync()
    fun enqueueFridgeEntry(kind: String, item: JSONObject?, draft: FridgeEntryDraft) = fridge.enqueueEntry(kind, item, draft)
    fun removeFridgeWish(item: JSONObject) = fridge.removeWish(item)
    fun reverseFridgeEvent(event: JSONObject) = fridge.reverseEvent(event)

    // ---- APM Project Hub (Issues, Ideas, Batch Train & Swarm) ----
    fun refreshProjectHub(silent: Boolean = false) = hubActions.refreshProjectHub(silent)
    fun refreshProjectHubIfStale(minIntervalMs: Long = 3_000L, silent: Boolean = true) = hubActions.refreshProjectHubIfStale(minIntervalMs, silent)
    fun uploadIssueAttachment(
        uri: Uri,
        preferImage: Boolean,
        onProgress: (Int) -> Unit = {},
        onDone: (PendingAttachmentItem?, String?) -> Unit
    ) = backlog.uploadIssueAttachment(uri, preferImage, onProgress, onDone)
    fun createIssue(
        project: String,
        title: String,
        desc: String,
        severity: String,
        module: String,
        evidenceRef: String? = null,
        notifyCoordinator: Boolean = false
    ) = hubActions.createIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)

    fun updateIssueStatus(issueId: String, nextStatus: String) = hubActions.updateIssueStatus(issueId, nextStatus)
    fun updateIssue(
        issueId: String,
        title: String,
        desc: String,
        severity: String,
        module: String,
        status: String?,
        evidenceRef: String?
    ) = hubActions.updateIssue(issueId, title, desc, severity, module, status, evidenceRef)

    fun discussIssue(issue: BacklogModels.IssueItem, origin: HandoffOrigin): String? = handoffs.discussIssue(issue, origin)
    fun undoHandoff(expected: PendingHandoffDraft): HandoffOrigin? = handoffs.undoHandoff(expected)
    fun moveHandoff(expected: PendingHandoffDraft, target: PocketModels.SessionItem): String? = handoffs.moveHandoff(expected, target)
    fun updateIssueDraft(draft: BacklogModels.IssueDraft) = backlog.updateIssueDraft(draft)
    fun clearIssueDraft() = backlog.clearIssueDraft()
    fun appendIssueDraftAttachment(item: PendingAttachmentItem) = backlog.appendIssueDraftAttachment(item)
    fun createIdea(project: String, title: String, notes: String, tags: String) = hubActions.createIdea(project, title, notes, tags)
    fun updateIdeaDraft(draft: BacklogModels.IdeaDraft) = backlog.updateIdeaDraft(draft)
    fun clearIdeaDraft() = backlog.clearIdeaDraft()
    fun appendIdeaDraftAttachment(item: PendingAttachmentItem) = backlog.appendIdeaDraftAttachment(item)
    fun updateIdeaStatus(ideaId: String, nextStatus: String) = hubActions.updateIdeaStatus(ideaId, nextStatus)
    fun updateIdea(ideaId: String, title: String, notes: String, tags: String, status: String) = hubActions.updateIdea(ideaId, title, notes, tags, status)
    fun discussIdea(idea: BacklogModels.IdeaItem, origin: HandoffOrigin): String? = handoffs.discussIdea(idea, origin)
    fun promoteIdeaToIssue(idea: BacklogModels.IdeaItem) = hubActions.promoteIdeaToIssue(idea)
    fun settleMission(missionId: String, memberIds: List<String>? = null, archiveSession: Boolean = false) = hubActions.settleMission(missionId, memberIds, archiveSession)
    fun haltMission(missionId: String, memberIds: List<String>, mode: String = "pause", reason: String = "手机端操作急停") = hubActions.haltMission(missionId, memberIds, mode, reason)
    private fun handleOfflineDemoSlashExecute(intent: SlashIntent) = demo.handleOfflineDemoSlashExecute(intent)

    // ---- AI Studio Live Controls & XML Tag Rules (IDEA-009 / IDEA-010) ----
    fun fetchAiStudioConfig() = studioSettings.fetchAiStudioConfig()
    fun patchAiStudioConfig(
        before: AiStudioConfigState,
        after: AiStudioConfigState,
        onDone: (Boolean) -> Unit = {}
    ) = studioSettings.patchAiStudioConfig(before, after, onDone)

    internal fun performAiStudioTurnAction(command: AiStudioTurnCommand, onDone: (RemoteTurnReceipt) -> Unit) =
        studioSettings.performAiStudioTurnAction(command, onDone)

    internal fun readAiStudioTurnReceipt(command: AiStudioTurnCommand, onDone: (RemoteTurnReceipt) -> Unit) =
        studioSettings.readAiStudioTurnReceipt(command, onDone)

    fun saveXmlTagRules(rules: List<XmlTagRule>) = preferences.saveXmlTagRules(rules)
    fun resetXmlTagRules() = preferences.resetXmlTagRules()

    // ---- Developer Architecture View (ISS-029 Phase 2) ----
    fun setDeveloperArchitectureEnabled(enabled: Boolean) = architecture.setDeveloperEnabled(enabled)
    fun refreshArchitecture(forceRefresh: Boolean = true) = architecture.fetchManifest(forceRefresh = forceRefresh)
    fun setArchitectureAudience(audience: ArchitectureModels.Audience) = architecture.setAudience(audience)
    fun selectArchitectureSection(sectionId: String) = architecture.selectSection(sectionId)

    data class FridgeEntryDraft(
        val name: String,
        val quantity: String,
        val unit: String,
        val location: String,
        val note: String,
        val quantityMode: String = "exact",
        val quantityLabel: String = "",
        val packSpec: String = "",
        val category: String = "",
        val color: String = "",
        val tags: List<String> = emptyList(),
        val aliases: List<String> = emptyList()
    )

    private fun homeCenterFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
        directoryFieldsChanged(prev, next) ||
            prev.connMeta.observedAt.isNotEmpty() != next.connMeta.observedAt.isNotEmpty() ||
            prev.nightMode != next.nightMode ||
            prev.themePalette != next.themePalette ||
            prev.useBubbleCanvas != next.useBubbleCanvas ||
            prev.appUpdate != next.appUpdate ||
            prev.fixtureScenario != next.fixtureScenario ||
            prev.offlineDemoMode != next.offlineDemoMode ||
            prev.fridgeSheetOpen != next.fridgeSheetOpen ||
            prev.fridgeQueueCount != next.fridgeQueueCount ||
            prev.architecture.developerEnabled != next.architecture.developerEnabled ||
            prev.projectHub != next.projectHub

    private fun settingsOverlayFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
        prev.nightMode != next.nightMode ||
            prev.activeSkinId != next.activeSkinId ||
            prev.paperJournal != next.paperJournal ||
            prev.themePalette != next.themePalette ||
            prev.streamPacePreset != next.streamPacePreset ||
            prev.edgeHandleLeft != next.edgeHandleLeft ||
            prev.fixtureScenario != next.fixtureScenario ||
            prev.demoTools != next.demoTools ||
            prev.offlineDemoMode != next.offlineDemoMode ||
            prev.appUpdate != next.appUpdate ||
            prev.richMediaCacheQuotaMb != next.richMediaCacheQuotaMb ||
            prev.richMediaCacheUsedBytes != next.richMediaCacheUsedBytes ||
            prev.sessionCacheRetentionDays != next.sessionCacheRetentionDays ||
            prev.connMeta.online != next.connMeta.online ||
            prev.connMeta.stale != next.connMeta.stale ||
            prev.connMeta.via != next.connMeta.via ||
            prev.rttMs != next.rttMs ||
            prev.architecture.developerEnabled != next.architecture.developerEnabled

    private fun dialogsFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
        prev.nightMode != next.nightMode ||
            prev.themePalette != next.themePalette ||
            (prev.activeSession != null) != (next.activeSession != null) ||
            prev.fridgeSheetOpen != next.fridgeSheetOpen ||
            prev.fridgeSubTab != next.fridgeSubTab ||
            prev.fridgeFilter != next.fridgeFilter ||
            prev.fridgeQuery != next.fridgeQuery ||
            prev.fridgeSyncing != next.fridgeSyncing ||
            prev.fridgeStatus != next.fridgeStatus ||
            prev.fridgeView !== next.fridgeView ||
            prev.fridgeCapabilities !== next.fridgeCapabilities ||
            prev.fridgeQueueCount != next.fridgeQueueCount ||
            prev.availableWorkspaces != next.availableWorkspaces ||
            prev.creatingSession != next.creatingSession ||
            prev.architecture != next.architecture ||
            prev.connMeta.online != next.connMeta.online ||
            prev.connMeta.stale != next.connMeta.stale ||
            prev.connMeta.via != next.connMeta.via ||
            prev.rttMs != next.rttMs ||
            prev.appUpdate != next.appUpdate ||
            prev.demoTools != next.demoTools ||
            prev.fixtureScenario != next.fixtureScenario ||
            prev.usageHeatmap != next.usageHeatmap ||
            prev.usageHeatmapLoading != next.usageHeatmapLoading ||
            prev.usageHeatmapError != next.usageHeatmapError ||
            prev.usageRecap != next.usageRecap ||
            prev.usageRecapPeriod != next.usageRecapPeriod ||
            prev.usageRecapLoading != next.usageRecapLoading ||
            prev.usageRecapError != next.usageRecapError ||
            prev.usageRecapUnsupported != next.usageRecapUnsupported

    private fun telemetryDialogFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
        prev.nightMode != next.nightMode ||
            prev.themePalette != next.themePalette ||
            prev.lastTelemetry !== next.lastTelemetry ||
            (prev.activeSession != null) != (next.activeSession != null)

    private fun handoffDraftFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean {
        if (prev.handoffDrafts.isEmpty() && next.handoffDrafts.isEmpty()) return false
        return prev.handoffDrafts != next.handoffDrafts ||
            prev.activeSession?.id != next.activeSession?.id ||
            prev.sendingOperations != next.sendingOperations ||
            prev.activeDraft.pendingOperationId != next.activeDraft.pendingOperationId ||
            prev.nightMode != next.nightMode ||
            prev.themePalette != next.themePalette ||
            prev.sessions != next.sessions
    }
}
