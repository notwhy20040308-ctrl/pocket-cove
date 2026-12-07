package com.lumi.agentpocket

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguageStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal const val APPEARANCE_MIRROR_PREFS = "pocket_appearance_mirror"

internal data class ColdStartHydrationData(
    val nightMode: Boolean,
    val themePalette: String,
    val activeSkinId: String,
    val streamPacePreset: StreamingRenderPacer.PacePreset,
    val edgeHandleLeft: Boolean,
    val useBubbleCanvas: Boolean,
    val useMapMode: Boolean,
    val fixtureScenario: WorkbenchModels.FixtureScenario,
    val demoTools: Boolean,
    val draftSessionIds: Set<String>,
    val sharedChanges: List<WorkbenchModels.SharedChangeItem>,
    val platformSchedules: List<WorkbenchModels.PlatformScheduleItem>,
    val savedHeroId: String,
    val sessions: List<PocketModels.SessionItem>,
    val projects: List<TimelineModel.ProjectGroup>,
    val serverTimelineSupported: Boolean,
    val statusLine: String,
    val initUpdate: AppUpdateController.InitialUpdateState,
    val usageHeatmap: UsageHeatmapSnapshot?,
    val usageRecap: UsageRecapSnapshot?,
    val architecture: ArchitectureModels.UiState,
    val xmlTagRules: List<XmlTagRule>,
    val richMediaCacheQuotaMb: Int,
    val richMediaCacheUsedBytes: Long,
    val sessionCacheRetentionDays: Int
)

/**
 * Pure cold-start state merger preserving any user-modified preferences made before SQLite hydration
 * finishes and suppressing stale directory cache when a cold-start pairing / connection change occurred.
 */
internal fun mergeColdStartHydration(
    current: AgentPocketUiState,
    hydrated: ColdStartHydrationData,
    userModifiedPrefs: Set<String>,
    allowCachedDirectory: Boolean
): AgentPocketUiState {
    val keepNight = "theme_night" in userModifiedPrefs
    val keepPalette = "theme_palette" in userModifiedPrefs
    val keepSkin = "active_skin_id" in userModifiedPrefs
    val keepPace = "stream_render_pace" in userModifiedPrefs
    val keepEdge = IDEA_PANEL_SIDE_KEY in userModifiedPrefs
    val keepBubbles = "dir_use_bubbles" in userModifiedPrefs
    val keepMap = "chat_use_map" in userModifiedPrefs
    val keepHero = "last_hero_id" in userModifiedPrefs
    val keepXml = "xml_tag_rules" in userModifiedPrefs
    val keepQuota = RichMediaCacheQuota.STORE_KEY in userModifiedPrefs
    val keepRetention = PocketStore.SESSION_CACHE_RETENTION_KEY in userModifiedPrefs
    val resolvedSkin = if (keepSkin) current.activeSkinId else hydrated.activeSkinId
    return current.copy(
        nightMode = if (keepNight) current.nightMode else hydrated.nightMode,
        themePalette = if (keepPalette) current.themePalette else hydrated.themePalette,
        activeSkinId = resolvedSkin,
        paperJournal = resolvedSkin == "paper_journal",
        streamPacePreset = if (keepPace) current.streamPacePreset else hydrated.streamPacePreset,
        edgeHandleLeft = if (keepEdge) current.edgeHandleLeft else hydrated.edgeHandleLeft,
        useBubbleCanvas = if (keepBubbles) current.useBubbleCanvas else hydrated.useBubbleCanvas,
        useMapMode = if (keepMap) current.useMapMode else hydrated.useMapMode,
        fixtureScenario = hydrated.fixtureScenario,
        demoTools = hydrated.demoTools,
        draftSessionIds = hydrated.draftSessionIds,
        sharedChanges = if (allowCachedDirectory) hydrated.sharedChanges else current.sharedChanges,
        platformSchedules = if (allowCachedDirectory) hydrated.platformSchedules else current.platformSchedules,
        savedHeroId = if (keepHero) current.savedHeroId else hydrated.savedHeroId,
        sessions = if (allowCachedDirectory) hydrated.sessions else current.sessions,
        projects = if (allowCachedDirectory) hydrated.projects else current.projects,
        serverTimelineSupported = if (allowCachedDirectory) hydrated.serverTimelineSupported else current.serverTimelineSupported,
        statusLine = if (allowCachedDirectory) hydrated.statusLine else current.statusLine,
        releaseChannel = hydrated.initUpdate.releaseChannel,
        devChannelNotice = hydrated.initUpdate.devChannelNotice,
        appUpdate = hydrated.initUpdate.appUpdate,
        uiConfig = hydrated.initUpdate.uiConfig,
        uiRelease = hydrated.initUpdate.uiRelease,
        usageHeatmap = hydrated.usageHeatmap,
        usageRecap = hydrated.usageRecap,
        architecture = hydrated.architecture,
        xmlTagRules = if (keepXml) current.xmlTagRules else hydrated.xmlTagRules,
        richMediaCacheQuotaMb = if (keepQuota) current.richMediaCacheQuotaMb else hydrated.richMediaCacheQuotaMb,
        richMediaCacheUsedBytes = hydrated.richMediaCacheUsedBytes,
        sessionCacheRetentionDays = if (keepRetention) current.sessionCacheRetentionDays else hydrated.sessionCacheRetentionDays
    )
}

internal fun persistentRichMediaRoot(noBackupFilesDir: File, cacheDir: File): File {
    val target = File(noBackupFilesDir, "rich_media_v1")
    val legacy = File(cacheDir, "rich_media_v1")
    if (!target.exists() && legacy.isDirectory) {
        noBackupFilesDir.mkdirs()
        // Move the index and media together. On a failed move, retain the readable cache and retry next launch.
        if (!legacy.renameTo(target) && !target.exists()) return legacy
    }
    return target
}

/**
 * Root coordinator ViewModel delegating domain logic to focused controllers:
 * - [WorkbenchDirectoryController] (sessions, projects, workspaces, account/context telemetry)
 * - [SessionHistoryController] (chat open/close, history pagination, SSE stream, cache)
 * - [SessionSendController] (drafts, queue/steer send, turn edit, receipts, stop)
 * - [AttachmentController] (attachment picking, chunked upload, retry)
 * - [SessionAuxController] (model settings, outline, tool trace, heatmap, metrics, health)
 * - [AppUpdateController] (signed OTA APK/delta updates & signed UI hot-config)
 */
class AgentPocketViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext
    val store = PocketStore(appContext)
    internal val hosts = PairedHostRegistry(appContext)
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
    }
    private val appearanceMirror = runCatching {
        appContext.getSharedPreferences(APPEARANCE_MIRROR_PREFS, Context.MODE_PRIVATE)
    }.getOrNull()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val prefDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val initReady = CompletableDeferred<Unit>()
    private val explicitPairingTriggered = AtomicBoolean(false)
    private val userModifiedPrefs = Collections.synchronizedSet(HashSet<String>())

    private val _state = MutableStateFlow(buildInitialFirstFrameState(app))
    val state: StateFlow<AgentPocketUiState> = _state.asStateFlow()

    private fun buildInitialFirstFrameState(app: Application): AgentPocketUiState {
        val prefs = appearanceMirror
        val isDebuggable = runCatching {
            app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        }.getOrDefault(false)
        val (verName, verCode, _) = runCatching { AppUpdater.currentAppInfo(appContext) }
            .getOrDefault(Triple("", 0L, null))
        if (prefs == null) {
            return AgentPocketUiState(
                demoTools = isDebuggable,
                appUpdate = AppUpdater.AppUpdateUiState(
                    currentVersionName = verName,
                    currentVersionCode = verCode
                )
            )
        }
        val night = prefs.getBoolean("theme_night", false)
        val palette = prefs.getString("theme_palette", "mint").orEmpty().ifBlank { "mint" }
        val skinId = normalizeSkinPreference(
            storedSkinId = prefs.getString("active_skin_id", "").orEmpty(),
            legacyChatSkin = "glass"
        )
        val streamPace = StreamingRenderPacer.PacePreset.parse(prefs.getString("stream_render_pace", "balanced").orEmpty())
        val edgeLeft = parseEdgeHandleLeft(prefs.getString(IDEA_PANEL_SIDE_KEY, EDGE_HANDLE_SIDE_RIGHT).orEmpty(), defaultLeft = false)
        val bubbles = prefs.getBoolean("dir_use_bubbles", true)
        val useMap = prefs.getBoolean("chat_use_map", false)
        return AgentPocketUiState(
            nightMode = night,
            themePalette = palette,
            activeSkinId = skinId,
            paperJournal = skinId == "paper_journal",
            streamPacePreset = streamPace,
            edgeHandleLeft = edgeLeft,
            useBubbleCanvas = bubbles,
            useMapMode = useMap,
            demoTools = isDebuggable,
            appUpdate = AppUpdater.AppUpdateUiState(
                currentVersionName = verName,
                currentVersionCode = verCode
            )
        )
    }

    private fun syncAppearanceMirror(
        night: Boolean? = null,
        palette: String? = null,
        skinId: String? = null,
        streamPace: StreamingRenderPacer.PacePreset? = null,
        edgeLeft: Boolean? = null,
        bubbles: Boolean? = null,
        useMap: Boolean? = null
    ) {
        val prefs = appearanceMirror ?: return
        prefs.edit().apply {
            if (night != null) putBoolean("theme_night", night)
            if (palette != null) putString("theme_palette", palette)
            if (skinId != null) putString("active_skin_id", skinId)
            if (streamPace != null) putString("stream_render_pace", streamPace.wire)
            if (edgeLeft != null) putString(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(edgeLeft))
            if (bubbles != null) putBoolean("dir_use_bubbles", bubbles)
            if (useMap != null) putBoolean("chat_use_map", useMap)
        }.apply()
    }
    internal val themeDocument: StateFlow<ThemeDocument?> get() = updates.themeDocument
    internal fun markThemeDisplayed(document: ThemeDocument) = updates.markThemeDisplayed(document)

    val pendingInteractions = phonePendingInteractions(appContext, store, viewModelScope)

    private val updates = AppUpdateController(appContext, store, viewModelScope, _state, ::showToast)
    private val attachments = AttachmentController(appContext, store, viewModelScope, _state, ::showToast)
    private val pairedHub = PairedWorkbenchHub(appContext, store, viewModelScope, _state, ::showToast)
    internal val engineeringHub = pairedHub.status
    private val backlog get() = pairedHub.activeBacklog
    fun toggleEngineeringHub(enabled: Boolean) = pairedHub.toggle(enabled)
    fun checkEngineeringHub() = pairedHub.refresh()
    private val architecture = ArchitectureController(appContext, store, viewModelScope, _state, ::showToast)
    private val aiStudio = AiStudioController(appContext, store, viewModelScope, ::showToast)

    private var auxRef: SessionAuxController? = null
    private var historyRef: SessionHistoryController? = null
    private var slashCommandsRef: SlashCommandController? = null
    private var richMediaClientRef: RichMediaClient? = null
    @Volatile
    private var appInForeground: Boolean = true
    private val autoEnabledDemoHandleKeys = Collections.synchronizedSet(HashSet<String>())
    private val offlineDemoEntitySeq = AtomicInteger(300)

    private val directory = WorkbenchDirectoryController(
        appContext = appContext,
        store = store,
        scope = viewModelScope,
        state = _state,
        showToast = ::showToast,
        onOpenChat = { openChat(it) },
        onCloseChat = { closeChat() },
        onCheckAutoUpdate = { updates.checkIfDue(60_000L) },
        onFetchUiConfig = { updates.fetchUiConfig() },
        onConnectionReset = {
            pairedHub.reset()
            pairedHub.refresh()
            pendingInteractions.connectionChanged()
            slashCommandsRef?.onConnectionChanged()
            historyRef?.onConnectionChanged()
            auxRef?.roundUsage?.connectionChanged()
        },
        onCacheGatewayChanged = {
            pairedHub.refresh()
            pendingInteractions.connectionChanged()
            withContext(Dispatchers.Main.immediate) {
                auxRef?.clearTelemetryCache()
                auxRef?.roundUsage?.connectionChanged()
            }
            withContext(Dispatchers.IO) {
                richMediaClientRef?.clearAll()
                _state.update { it.copy(richMediaCacheUsedBytes = 0L) }
            }
        }
    )

    internal val slashCommands = SlashCommandController(
        appContext,
        store,
        viewModelScope,
        directory::connectionScopeId,
        ::fetchSessionOutline,
        onOfflineDemoExecute = ::handleOfflineDemoSlashExecute
    ).also { slashCommandsRef = it }

    internal val richMediaCache: RichMediaCache = RichMediaCache(
        rootDir = persistentRichMediaRoot(appContext.noBackupFilesDir, appContext.cacheDir),
        initialQuotaBytes = RichMediaCacheQuota.parse("192").bytes
    )

    internal val richMediaClient: RichMediaClient = RichMediaClient(
        cache = richMediaCache,
        transport = PocketHttpRichMediaTransport(appContext, store),
        scopeProvider = { directory.connectionScopeId() },
        onSourceMessageRefresh = { sid, refKey ->
            historyRef?.refreshSourceMessageOnceForMedia(sid, refKey) ?: false
        }
    ).also { richMediaClientRef = it }

    private val aux = SessionAuxController(
        appContext = appContext,
        store = store,
        scope = viewModelScope,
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

    private val referenceNavigation = SessionReferenceNavigation(
        active = { state.value.activeSession },
        account = { directory.accountConnectionGeneration },
        resolve = { id ->
            directory.findSessionItem(id) ?: withContext(Dispatchers.IO) {
                val row = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/${Uri.encode(id)}", null)
                if (row.optString("id") == id) PocketModels.parseSession(row, store) else null
            }
        },
        open = ::enterChat,
        unavailable = { showToast(appContext.localizedString(R.string.vm_toast_cannot_open_session)) },
        onDepthChanged = { depth ->
            _state.update { if (it.sessionBackStackDepth == depth) it else it.copy(sessionBackStackDepth = depth) }
        }
    )

    init {
        history = SessionHistoryController(
            appContext = appContext,
            store = store,
            scope = viewModelScope,
            state = _state,
            directory = directory,
            updates = updates,
            aux = aux,
            showToast = ::showToast,
            loadDraft = { sender.loadDraft(it) },
            onObservedSubmission = { sid, op -> sender.reconcileObservedSubmission(sid, op) }
        ).also { historyRef = it }
        sender = SessionSendController(
            appContext = appContext,
            store = store,
            scope = viewModelScope,
            state = _state,
            history = history,
            directory = directory,
            showToast = ::showToast,
            onOpenChat = { openChat(it) }
        )

        val isDebuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val initConnGen = directory.currentConnectionGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            var savedActiveSid = ""
            var cachedSessions: List<PocketModels.SessionItem> = emptyList()
            try {
                val initUpdate = updates.loadInitialState()
                val night = store.get("theme_night", "0") == "1"
                val palette = store.get("theme_palette", "mint").ifBlank { "mint" }
                val savedSkinId = normalizeSkinPreference(
                    storedSkinId = store.get("active_skin_id", ""),
                    legacyChatSkin = store.get("chat_skin", "glass")
                )
                val streamPace = StreamingRenderPacer.PacePreset.parse(store.get("stream_render_pace", "balanced"))
                val savedEdgeHandleLeft = parseEdgeHandleLeft(store.get(IDEA_PANEL_SIDE_KEY, EDGE_HANDLE_SIDE_RIGHT), defaultLeft = false)
                val bubbles = store.get("dir_use_bubbles", "1") != "0"
                val useMap = store.get("chat_use_map", "0") == "1"
                val savedHero = store.get("last_hero_id", "")
                savedActiveSid = store.get("active_session_id", "")
                val savedFixture = WorkbenchModels.FixtureScenario.LIVE
                val draftIds = sender.loadDraftIndex()
                val cachedDir = directory.loadCachedDirectory(savedFixture)
                cachedSessions = cachedDir.sessions
                val cachedHeatmap = aux.loadCachedUsageHeatmap()
                val cachedRecap = aux.loadCachedUsageRecap("day")
                val initArchitecture = architecture.loadInitialState()
                val savedXmlTagRules = RichTagParser.loadRules(store)
                val savedRichMediaQuota = RichMediaCacheQuota.parse(store.get(RichMediaCacheQuota.STORE_KEY, "192"))
                if (RichMediaCacheQuota.STORE_KEY !in userModifiedPrefs) {
                    richMediaCache.setQuotaBytes(savedRichMediaQuota.bytes)
                }
                val initialRichMediaUsed = richMediaCache.usageSnapshot().totalBytes
                val savedSessionCacheRetention = SessionCacheRetention.fromDays(store.getSessionCacheRetentionDays())

                val modifiedSnapshot = synchronized(userModifiedPrefs) { userModifiedPrefs.toSet() }
                syncAppearanceMirror(
                    night = if ("theme_night" in modifiedSnapshot) null else night,
                    palette = if ("theme_palette" in modifiedSnapshot) null else palette,
                    skinId = if ("active_skin_id" in modifiedSnapshot) null else savedSkinId,
                    streamPace = if ("stream_render_pace" in modifiedSnapshot) null else streamPace,
                    edgeLeft = if (IDEA_PANEL_SIDE_KEY in modifiedSnapshot) null else savedEdgeHandleLeft,
                    bubbles = if ("dir_use_bubbles" in modifiedSnapshot) null else bubbles,
                    useMap = if ("chat_use_map" in modifiedSnapshot) null else useMap
                )

                val allowCachedDir = !explicitPairingTriggered.get() && directory.currentConnectionGeneration() == initConnGen
                val hydrated = ColdStartHydrationData(
                    nightMode = night,
                    themePalette = palette,
                    activeSkinId = savedSkinId,
                    streamPacePreset = streamPace,
                    edgeHandleLeft = savedEdgeHandleLeft,
                    useBubbleCanvas = bubbles,
                    useMapMode = useMap,
                    fixtureScenario = savedFixture,
                    demoTools = isDebuggable,
                    draftSessionIds = draftIds,
                    sharedChanges = if (savedFixture != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixtureSharedChanges() else emptyList(),
                    platformSchedules = if (savedFixture != WorkbenchModels.FixtureScenario.LIVE) WorkbenchModels.fixturePlatformSchedules() else emptyList(),
                    savedHeroId = savedHero,
                    sessions = cachedDir.sessions,
                    projects = cachedDir.projects,
                    serverTimelineSupported = cachedDir.serverTimelineSupported,
                    statusLine = if (cachedDir.sessions.isNotEmpty()) {
                        appContext.localizedString(R.string.dir_status_local_cache_count, cachedDir.sessions.size)
                    } else {
                        appContext.localizedString(R.string.dir_status_syncing_constellation)
                    },
                    initUpdate = initUpdate,
                    usageHeatmap = cachedHeatmap,
                    usageRecap = cachedRecap,
                    architecture = initArchitecture,
                    xmlTagRules = savedXmlTagRules,
                    richMediaCacheQuotaMb = savedRichMediaQuota.mb,
                    richMediaCacheUsedBytes = initialRichMediaUsed,
                    sessionCacheRetentionDays = savedSessionCacheRetention.days
                )
                _state.update { cur ->
                    val curModified = synchronized(userModifiedPrefs) { userModifiedPrefs.toSet() }
                    val curAllowDir = allowCachedDir && !explicitPairingTriggered.get() && directory.currentConnectionGeneration() == initConnGen
                    mergeColdStartHydration(cur, hydrated, curModified, curAllowDir)
                }
                runCatching { store.pruneUnusedSessionCaches() }
            } finally {
                initReady.complete(Unit)
            }
            withContext(Dispatchers.Main.immediate) {
                AppUpdateCheckJob.schedule(appContext)
                val pairedOrReset = explicitPairingTriggered.get() || directory.currentConnectionGeneration() != initConnGen
                if (!pairedOrReset) {
                    refreshSessionsAndTimeline()
                }
                aux.prewarmUsageHeatmapIfDue()
                checkAppUpdate(manual = false)
                fetchUiConfig()

                if (!pairedOrReset && savedActiveSid.isNotEmpty() && _state.value.activeSession == null) {
                    cachedSessions.firstOrNull { it.id == savedActiveSid }?.let { openChat(it) }
                }
            }
        }
    }

    override fun onCleared() {
        pairedHub.reset()
        pendingInteractions.close()
        stopStream()
        store.close()
        super.onCleared()
    }

    // ---- Preferences & Navigation ----
    fun saveHeroId(id: String) {
        if (id.isNotBlank() && id != _state.value.savedHeroId) {
            userModifiedPrefs.add("last_hero_id")
            _state.update { it.copy(savedHeroId = id) }
            viewModelScope.launch(prefDispatcher) { runCatching { store.put("last_hero_id", id) } }
        }
    }

    fun consumeToast() { _state.update { it.copy(toastMessage = null) } }
    fun showToast(msg: String) { _state.update { it.copy(toastMessage = msg) } }

    fun toggleNightMode() {
        val next = !_state.value.nightMode
        userModifiedPrefs.add("theme_night")
        _state.update { it.copy(nightMode = next) }
        syncAppearanceMirror(night = next)
        viewModelScope.launch(prefDispatcher) { runCatching { store.put("theme_night", if (next) "1" else "0") } }
    }

    fun cycleDayPalette() {
        val cur = _state.value
        val next = if (cur.nightMode) cur.themePalette else DreamColors.nextDayPalette(cur.themePalette)
        setTheme(night = false, palette = next)
        showToast(appContext.localizedString(R.string.vm_toast_palette, appContext.localizedString(DreamColors.paletteLabelRes(next, false))))
    }

    fun setActiveSkin(skinId: String) {
        val resolved = normalizeSkinPreference(storedSkinId = skinId, legacyChatSkin = "")
        userModifiedPrefs.add("active_skin_id")
        _state.update { it.copy(activeSkinId = resolved, paperJournal = resolved == "paper_journal") }
        syncAppearanceMirror(skinId = resolved)
        viewModelScope.launch(prefDispatcher) {
            runCatching {
                store.putAll(
                    mapOf(
                        "active_skin_id" to resolved,
                        "chat_skin" to if (resolved == "paper_journal") "paper" else "glass"
                    )
                )
            }
        }
    }

    fun setPaperJournal(enabled: Boolean) {
        setActiveSkin(if (enabled) "paper_journal" else "liquid_glass")
    }

    fun setTheme(night: Boolean, palette: String = _state.value.themePalette) {
        val resolvedPalette = palette.ifBlank { "mint" }
        userModifiedPrefs.add("theme_night")
        userModifiedPrefs.add("theme_palette")
        _state.update { it.copy(nightMode = night, themePalette = resolvedPalette) }
        syncAppearanceMirror(night = night, palette = resolvedPalette)
        viewModelScope.launch(prefDispatcher) {
            runCatching {
                store.putAll(
                    mapOf(
                        "theme_night" to if (night) "1" else "0",
                        "theme_palette" to resolvedPalette
                    )
                )
            }
        }
    }

    fun setStreamPacePreset(preset: StreamingRenderPacer.PacePreset) {
        userModifiedPrefs.add("stream_render_pace")
        _state.update { it.copy(streamPacePreset = preset) }
        syncAppearanceMirror(streamPace = preset)
        viewModelScope.launch(prefDispatcher) { runCatching { store.put("stream_render_pace", preset.wire) } }
    }

    fun setEdgeHandleLeft(left: Boolean) {
        userModifiedPrefs.add(IDEA_PANEL_SIDE_KEY)
        _state.update { it.copy(edgeHandleLeft = left) }
        syncAppearanceMirror(edgeLeft = left)
        viewModelScope.launch(prefDispatcher) { runCatching { store.put(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(left)) } }
    }

    fun setRichMediaCacheQuota(quotaMb: Int) {
        val tier = RichMediaCacheQuota.fromMb(quotaMb)
        userModifiedPrefs.add(RichMediaCacheQuota.STORE_KEY)
        _state.update { it.copy(richMediaCacheQuotaMb = tier.mb) }
        viewModelScope.launch(prefDispatcher) {
            runCatching { store.put(RichMediaCacheQuota.STORE_KEY, tier.mb.toString()) }
            richMediaCache.setQuotaBytes(tier.bytes)
            val used = richMediaCache.usageSnapshot().totalBytes
            _state.update { it.copy(richMediaCacheQuotaMb = tier.mb, richMediaCacheUsedBytes = used) }
        }
        showToast(appContext.localizedString(R.string.vm_toast_preview_cache_limit, tier.mb))
    }

    fun setSessionCacheRetention(days: Int) {
        val tier = SessionCacheRetention.fromDays(days)
        userModifiedPrefs.add(PocketStore.SESSION_CACHE_RETENTION_KEY)
        _state.update { it.copy(sessionCacheRetentionDays = tier.days) }
        viewModelScope.launch(prefDispatcher) {
            runCatching { store.setSessionCacheRetentionDays(tier.days) }
        }
        val localizedCtx = AppLanguageStore.wrapContext(appContext)
        val labelRes = when (tier) {
            SessionCacheRetention.DAYS_7 -> R.string.settings_session_cache_retention_7d
            SessionCacheRetention.DAYS_14 -> R.string.settings_session_cache_retention_14d
            SessionCacheRetention.DAYS_30 -> R.string.settings_session_cache_retention_30d
            SessionCacheRetention.UNLIMITED -> R.string.settings_session_cache_retention_unlimited
        }
        showToast(localizedCtx.getString(R.string.settings_session_cache_retention_toast, localizedCtx.getString(labelRes)))
    }

    fun clearRichMediaCache() {
        viewModelScope.launch(Dispatchers.IO) {
            richMediaClient.clearAll()
            val used = richMediaCache.usageSnapshot().totalBytes
            _state.update { it.copy(richMediaCacheUsedBytes = used) }
        }
        showToast(appContext.localizedString(R.string.vm_toast_preview_cache_cleared))
    }

    fun refreshRichMediaCacheUsage() {
        viewModelScope.launch(Dispatchers.IO) {
            val used = richMediaCache.usageSnapshot().totalBytes
            _state.update { it.copy(richMediaCacheUsedBytes = used) }
        }
    }

    fun cycleStreamPacePreset() {
        val all = StreamingRenderPacer.PacePreset.entries
        val curIdx = all.indexOf(_state.value.streamPacePreset).coerceAtLeast(0)
        val next = all[(curIdx + 1) % all.size]
        setStreamPacePreset(next)
        showToast(appContext.localizedString(R.string.vm_toast_stream_pace, next.label, next.summary))
    }

    fun switchMainTab(tab: String) {
        if (_state.value.activeSession != null) closeChatToHome()
        _state.update { it.copy(mainTab = tab) }
        refreshSessionsAndTimeline()
    }

    fun setPerspective(p: String) {
        _state.update { it.copy(perspective = p, lastHomePerspective = p) }
        if (p == "platform" && !_state.value.offlineDemoMode) {
            backlog?.refreshIfStale(minIntervalMs = 3_000L, silent = true)
        }
    }

    fun setPlatformFilter(platform: String) { _state.update { it.copy(platformFilter = platform) } }

    fun toggleBubbleCanvas() {
        val next = !_state.value.useBubbleCanvas
        userModifiedPrefs.add("dir_use_bubbles")
        _state.update { it.copy(useBubbleCanvas = next) }
        syncAppearanceMirror(bubbles = next)
        viewModelScope.launch(prefDispatcher) { runCatching { store.put("dir_use_bubbles", if (next) "1" else "0") } }
    }

    fun toggleMapMode() {
        val next = !_state.value.useMapMode
        userModifiedPrefs.add("chat_use_map")
        _state.update { it.copy(useMapMode = next) }
        syncAppearanceMirror(useMap = next)
        viewModelScope.launch(prefDispatcher) { runCatching { store.put("chat_use_map", if (next) "1" else "0") } }
    }

    fun setLandscapeMap(landscape: Boolean) { _state.update { it.copy(landscapeMap = landscape) } }

    // ---- Workbench Directory & Lifecycle ----
    fun refreshWorkspaces() {
        if (_state.value.offlineDemoMode) {
            _state.update { st ->
                val merged = (OfflineDemoPackRepository.demoWorkspaces() + st.availableWorkspaces)
                    .distinctBy { it.lowercase(Locale.ROOT) }
                st.copy(availableWorkspaces = merged)
            }
            return
        }
        directory.refreshWorkspaces()
    }

    fun createSession(
        agent: String,
        cwd: String,
        title: String,
        initialMessage: String,
        onSuccess: (PocketModels.SessionItem) -> Unit,
        onError: (String) -> Unit,
        approvalPolicy: String = "",
        sandbox: String = ""
    ) {
        if (_state.value.offlineDemoMode) {
            val cleanAgent = agent.trim().lowercase(Locale.ROOT).ifEmpty { "codex" }
            val seq = offlineDemoEntitySeq.incrementAndGet()
            val sid = "${WorkbenchFixtures.OFFLINE_DEMO_PREFIX}$cleanAgent-custom-$seq"
            val nowMs = System.currentTimeMillis()
            val nowIso = PocketModels.nowIsoUtc()
            val projectKey = ProjectCoordinatorStore.normalizeProjectKey(
                cwd.trim().ifEmpty { OfflineDemoShowcaseData.DEMO_PROJECT_GATEWAY }
            )
            val display = title.trim().ifEmpty {
                initialMessage.trim().take(36).ifEmpty { "$cleanAgent · $projectKey" }
            }
            val caps = listOf("read", "observe", "send", "steer", "interruptTurn", "cancelQueued", "modelSettings", "sessionOutline")
            val rawObj = JSONObject().apply {
                put("id", sid)
                put("agent", cleanAgent)
                put("title", display)
                put("displayTitle", display)
                put("preview", initialMessage.trim().take(80))
                put("status", "idle")
                put("writable", true)
                put("updatedAt", nowIso)
                put("timestampMs", nowMs)
                put("cwd", cwd.trim().ifEmpty { OfflineDemoShowcaseData.DEMO_WORKSPACES.first() })
                put("modelId", if (cleanAgent == "antigravity") "gemini-3.5-pro" else "gpt-5.4")
                put("accountRef", if (cleanAgent == "antigravity") "demo:antigravity" else "demo:codex")
                put("capabilities", JSONArray(caps))
                put("slashCatalog", JSONObject().put("scopeId", "demo:$cleanAgent").put("catalogRevision", "demo-slash-v1").put("availability", "available"))
                put("project", JSONObject().put("id", projectKey).put("name", projectKey))
            }
            val created = PocketModels.SessionItem().apply {
                id = sid
                this.agent = cleanAgent
                nativeId = "demo-custom-$seq"
                displayTitle = display
                preview = initialMessage.trim().take(80)
                status = "idle"
                writable = true
                updatedAt = nowIso
                timestampMs = nowMs
                projectId = projectKey
                projectName = projectKey
                projectSource = "path"
                projectColor = 0xFF0E9F8A.toInt()
                accountRef = if (cleanAgent == "antigravity") "demo:antigravity" else "demo:codex"
                modelId = if (cleanAgent == "antigravity") "gemini-3.5-pro" else "gpt-5.4"
                capabilities.addAll(caps)
                raw = rawObj
            }
            if (initialMessage.isNotBlank()) {
                history.appendOfflineDemoMessage(
                    sid,
                    JSONObject().apply {
                        put("id", "demo-user-init-$seq")
                        put("role", "user")
                        put("text", initialMessage.trim())
                        put("createdAt", nowIso)
                        put("timestampMs", nowMs)
                        put("status", "final")
                    }
                )
                history.appendOfflineDemoMessage(
                    sid,
                    JSONObject().apply {
                        put("id", "demo-asst-init-$seq")
                        put("role", "assistant")
                        put("text", OfflineDemoPackRepository.simulatedReply(sid, cleanAgent, initialMessage.trim(), appContext))
                        put("createdAt", PocketModels.nowIsoUtc())
                        put("timestampMs", System.currentTimeMillis())
                        put("status", "final")
                    }
                )
            }
            _state.update { st ->
                val nextSessions = listOf(created) + st.sessions.filterNot { it.id == sid }
                st.copy(
                    sessions = nextSessions,
                    totalSessionCount = nextSessions.size,
                    projects = WorkbenchFixtures.offlineDemoProjects(nextSessions)
                )
            }
            onSuccess(created)
            openChat(created)
            showToast(appContext.localizedString(R.string.dir_toast_created, created.displayTitle))
            return
        }
        directory.createSession(
            agent = agent,
            cwd = cwd,
            title = title,
            initialMessage = initialMessage,
            onSuccess = onSuccess,
            onError = onError,
            approvalPolicy = approvalPolicy,
            sandbox = sandbox
        )
    }

    fun refreshChatPin() = directory.refreshChatPin()
    fun setSessionPin(id: String, pinned: Boolean) {
        if (_state.value.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(id)) {
            val nowIso = if (pinned) PocketModels.nowIsoUtc() else null
            _state.update { st ->
                fun updateItem(item: PocketModels.SessionItem): PocketModels.SessionItem {
                    val nextRaw = JSONObject(item.raw?.toString() ?: "{}")
                        .put("id", item.id)
                        .put("pinned", pinned)
                        .put("pinnedAt", nowIso ?: JSONObject.NULL)
                        .put("pinSource", "mobile")
                    return PocketModels.parseSession(nextRaw, null)
                }
                val nextSessions = st.sessions.map { if (it.id == id) updateItem(it) else it }
                val nextActive = st.activeSession?.let { if (it.id == id) updateItem(it) else it }
                st.copy(
                    sessions = nextSessions,
                    activeSession = nextActive,
                    activePinRow = if (st.activeSession?.id == id) nextActive else st.activePinRow
                )
            }
            return
        }
        directory.setSessionPin(id, pinned)
    }

    fun archiveSession(session: PocketModels.SessionItem) {
        if (_state.value.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(session.id)) {
            val sid = session.id
            val wasActive = _state.value.activeSession?.id == sid
            _state.update { st ->
                val nextSessions = st.sessions.filterNot { it.id == sid }
                st.copy(
                    sessions = nextSessions,
                    totalSessionCount = nextSessions.size,
                    projects = WorkbenchFixtures.offlineDemoProjects(nextSessions)
                )
            }
            if (wasActive) closeChatToHome()
            showToast(appContext.localizedString(R.string.dir_toast_archived, session.displayTitle))
            return
        }
        directory.archiveSession(session)
    }
    fun renameActiveSession(alias: String) = directory.renameActiveSession(alias)
    fun setFixtureScenario(scenario: WorkbenchModels.FixtureScenario) = directory.setFixtureScenario(scenario)
    fun enterOfflineDemo() {
        val wasInDemo = _state.value.offlineDemoMode
        if (!wasInDemo) {
            pairedHub.reset()
        }
        history.clearOfflineDemoConversations()
        sender.clearOfflineDemoDrafts()
        slashCommands.clearOfflineDemoState()
        SubagentInspectorCache.clear()
        enableDemoEdgeHandlesIfUnset()
        val demoPending = WorkbenchFixtures.offlineDemoPendingInteractions(appContext)
        pendingInteractions.enterOfflineDemo(demoPending) { _ ->
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.demo_toast_pending_answered))
        }
        directory.enterOfflineDemo()
        val demoHub = OfflineDemoPackRepository.projectHub(appContext)
        _state.update { st ->
            st.copy(
                projectHub = demoHub,
                availableWorkspaces = OfflineDemoPackRepository.demoWorkspaces()
            )
        }
    }

    fun resetOfflineDemo() {
        val demoPending = WorkbenchFixtures.offlineDemoPendingInteractions(appContext)
        val demoHub = OfflineDemoPackRepository.projectHub(appContext)
        directory.resetOfflineDemo(
            onClearDemoState = {
                history.clearOfflineDemoConversations()
                sender.clearOfflineDemoDrafts()
                slashCommands.clearOfflineDemoState()
                SubagentInspectorCache.clear()
                FileDiffEtagCache.clear()
                MarkdownDocEtagCache.clear()
                enableDemoEdgeHandlesIfUnset()
                pendingInteractions.enterOfflineDemo(demoPending) { _ ->
                    val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
                    showToast(localized.getString(R.string.demo_toast_pending_answered))
                }
            },
            onReopenActiveDemoSession = { freshSession ->
                enterChat(freshSession)
            }
        )
        _state.update { st ->
            if (st.offlineDemoMode) {
                st.copy(
                    projectHub = demoHub,
                    availableWorkspaces = OfflineDemoPackRepository.demoWorkspaces()
                )
            } else st
        }
    }

    fun exitOfflineDemo() {
        restoreAutoEnabledDemoEdgeHandles()
        directory.exitOfflineDemo(
            onClearDemoConversations = {
                history.clearOfflineDemoConversations()
                sender.clearOfflineDemoDrafts()
                slashCommands.clearOfflineDemoState()
                SubagentInspectorCache.clear()
                pendingInteractions.exitOfflineDemo()
            }
        )
        _state.update { it.copy(projectHub = BacklogModels.ProjectHubState()) }
        pairedHub.refresh()
    }

    private fun enableDemoEdgeHandlesIfUnset() {
        viewModelScope.launch(prefDispatcher) {
            runCatching {
                for (projectKey in OfflineDemoPackRepository.demoProjectHandleKeys()) {
                    val prefKey = "idea_panel_enabled:$projectKey"
                    if (store.get(prefKey, "").isEmpty()) {
                        store.put(prefKey, "1")
                        autoEnabledDemoHandleKeys.add(prefKey)
                    }
                }
            }
        }
    }

    private fun restoreAutoEnabledDemoEdgeHandles() {
        val keys = synchronized(autoEnabledDemoHandleKeys) {
            autoEnabledDemoHandleKeys.toList().also { autoEnabledDemoHandleKeys.clear() }
        }
        if (keys.isEmpty()) return
        viewModelScope.launch(prefDispatcher) {
            runCatching {
                for (prefKey in keys) {
                    if (store.get(prefKey, "") == "1") {
                        store.put(prefKey, "")
                    }
                }
            }
        }
    }
    fun refreshSessionsAndTimeline() {
        if (_state.value.offlineDemoMode) return
        directory.refreshDirectory(includeTimeline = true)
        backlog?.refreshIfStale(minIntervalMs = 2_000L, silent = true)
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

    fun applyPairingPayload(payload: AgentPocketPairingPayload) {
        explicitPairingTriggered.set(true)
        directory.bumpConnectionGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            initReady.await()
            val nextPub = payload.publicBase.ifEmpty { store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL) }
            val nextLan = payload.lanBase.ifEmpty { store.get("lan_base", BuildConfigLocal.LAN_BASE_URL) }
            val nextRelay = store.get("relay_base", "")
            val nextInvite = store.get("relay_invite", "")
            val nextKey = payload.appKey.ifEmpty { store.get("app_key", "") }
            val changed = directory.saveConnectionSuspend(
                mode = payload.mode,
                pubUrl = nextPub,
                lanUrl = nextLan,
                relayUrl = nextRelay,
                relayInvite = nextInvite,
                appKey = nextKey
            )
            if (!changed) {
                withContext(Dispatchers.Main.immediate) {
                    refreshSessionsAndTimeline()
                }
            }
        }
    }

    // ---- Chat History & Stream ----
    internal fun openSessionReference(sourceId: String, targetId: String, reading: ReadingAnchor?) {
        viewModelScope.launch { referenceNavigation.follow(sourceId, targetId, reading) }
    }

    internal fun takeReferenceReading(id: String?) = referenceNavigation.takeReading(id)

    fun openChat(session: PocketModels.SessionItem) {
        referenceNavigation.clear()
        enterChat(session)
    }

    internal fun openNestedChat(target: PocketModels.SessionItem, reading: ReadingAnchor? = null) {
        referenceNavigation.openNested(target, reading)
    }

    private fun enterChat(session: PocketModels.SessionItem) {
        _state.update { it.copy(activePinRow = null, slashHint = SlashCatalogHint.read(session.id, session.raw)) }
        if (_state.value.activeSession?.id != session.id) {
            _state.update { it.copy(aiStudioConfig = null, aiStudioConfigLoading = false, aiStudioConfigSaving = false) }
        }
        history.openChat(session)
    }

    fun closeChat() {
        if (referenceNavigation.back()) return
        exitChatToHome()
    }

    fun closeChatToHome() {
        referenceNavigation.clear()
        exitChatToHome()
    }

    private fun exitChatToHome() {
        _state.update {
            it.copy(
                sessionBackStackDepth = 0,
                aiStudioConfig = null,
                aiStudioConfigLoading = false,
                aiStudioConfigSaving = false
            )
        }
        history.closeChat()
        if (!_state.value.offlineDemoMode) {
            backlog?.refreshIfStale(minIntervalMs = 2_000L, silent = true)
        }
    }
    fun loadMessagesAround(messageId: String, onLoaded: (Boolean) -> Unit = {}) = history.loadMessagesAround(messageId, onLoaded)
    fun fetchSessionMapAndLatest(sid: String) = history.fetchSessionMapAndLatest(sid)
    fun refreshSessionSendState(sid: String) = history.refreshSessionSendState(sid)
    fun loadOlderMessages() = history.loadOlderMessages()
    fun searchSessionMessages(query: String, forceImmediate: Boolean = false) = history.searchSessionMessages(query, forceImmediate)
    fun setAppForeground(foreground: Boolean) {
        appInForeground = foreground
        history.setForeground(foreground)
    }

    fun resumeStreamIfActive() {
        if (!appInForeground) return
        history.resumeStreamIfActive()
        if (!_state.value.offlineDemoMode) {
            backlog?.refreshIfStale(minIntervalMs = 3_000L, silent = true)
        }
    }
    fun stopStream() = history.stopStream()

    // ---- Drafts, Messaging & Operations ----
    fun updateActiveDraft(newText: String) = sender.updateActiveDraft(newText)
    fun clearSteerConflict() = sender.clearSteerConflict()
    private val themeDeliveries = ThemeDeliveries()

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
    fun stopActiveSession() {
        sender.stopActiveSession()
        val cur = _state.value
        if (cur.offlineDemoMode && cur.sessionGoal != null && isServerGoalActive(cur.sessionGoal)) {
            val nowIso = PocketModels.nowIsoUtc()
            val archived = cur.sessionGoal.copy(
                status = "paused",
                updatedAt = nowIso,
                completedAt = nowIso
            )
            _state.update { st ->
                if (!st.offlineDemoMode) st
                else st.copy(
                    sessionGoal = null,
                    sessionPastGoals = RunProgressModels.dedupePastGoals(listOf(archived) + st.sessionPastGoals, limit = 5),
                    runProgress = null
                )
            }
        }
    }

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
    private var preferredRouteProbe: kotlinx.coroutines.Job? = null
    private var lastPreferredRouteProbeMs = -45_000L
    private val probeGeneration = AtomicLong(0L)

    private data class AutoRouteProbeOutcome(
        val previous: PocketHttp.Endpoint?,
        val current: PocketHttp.Endpoint?,
        val switchedToFaster: Boolean,
        val sameGateway: Boolean,
        val healthy: Boolean,
        val reportedChannel: String?,
        val observedRttMs: Long,
    )

    private fun applyProbeConnectionState(
        connected: Boolean,
        reportedChannel: String?,
        activeEndpointChannel: String?,
        observedRttMs: Long,
    ) {
        val nowObservedAt = PocketModels.nowIsoUtc()
        _state.update { st ->
            if (st.offlineDemoMode || st.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) st
            else {
                val update = resolveReconnectMetaUpdate(
                    connected = connected,
                    reportedChannel = reportedChannel,
                    activeEndpointChannel = activeEndpointChannel,
                    previousVia = st.connMeta.via,
                    observedRttMs = observedRttMs,
                    previousRttMs = st.rttMs,
                    observedAt = nowObservedAt,
                )
                st.copy(
                    connMeta = PocketModels.ConnectionMeta().apply {
                        this.via = update.via
                        this.observedAt = update.observedAt
                        this.online = update.online
                        this.stale = update.stale
                    },
                    rttMs = update.rttMs,
                )
            }
        }
    }

    fun preferFasterConnection(
        networkRecovered: Boolean = false,
        fromForegroundResume: Boolean = false,
    ) {
        if (!appInForeground) return
        viewModelScope.launch {
            if (!appInForeground) return@launch
            val snap = _state.value
            if (snap.offlineDemoMode || snap.fixtureScenario == WorkbenchModels.FixtureScenario.OFFLINE_STALE) {
                return@launch
            }
            val curConn = snap.connMeta
            val currentlyOffline = !curConn.online || curConn.stale
            val degradedRtt = snap.rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS
            val needsAuthoritativeCheck = shouldTriggerAuthoritativeAutoRecovery(
                networkRecovered = networkRecovered,
                currentlyOffline = currentlyOffline,
                rttMs = snap.rttMs,
                fromForegroundResume = fromForegroundResume,
            )
            val now = android.os.SystemClock.elapsedRealtime()
            val minIntervalMs = if (needsAuthoritativeCheck) 2_500L else 45_000L
            if (!networkRecovered && (preferredRouteProbe?.isActive == true ||
                    now - lastPreferredRouteProbeMs < minIntervalMs)) {
                return@launch
            }
            if (networkRecovered && preferredRouteProbe?.isActive == true) {
                preferredRouteProbe?.cancel()
            }
            lastPreferredRouteProbeMs = now
            val gen = probeGeneration.incrementAndGet()
            if (needsAuthoritativeCheck) {
                PocketHttp.clearRouteCooldowns()
                PocketHttp.markForegroundResumed()
                AppLogManager.log(
                    "net_conn",
                    "preferFasterConnection trigger recovered=$networkRecovered resume=$fromForegroundResume offline=$currentlyOffline degradedRtt=$degradedRtt via=${curConn.via}"
                )
            }
            preferredRouteProbe = viewModelScope.launch {
                if (!appInForeground) return@launch
                val probeOutcome = withContext(Dispatchers.IO) {
                    val prevEp = PocketHttp.activeEndpoint(store)
                    val beforeGw = PocketHttp.knownGatewayId(store, prevEp)
                    val switchedToFaster = PocketHttp.probeAndPreferFasterEndpoint(appContext, store)
                    val ping = if (!switchedToFaster && needsAuthoritativeCheck) {
                        PocketHttp.pingAnyHealthyEndpoint(appContext, store)
                    } else null
                    val curEp = PocketHttp.activeEndpoint(store)
                    val afterGw = PocketHttp.knownGatewayId(store, curEp)
                    val healthy = switchedToFaster || (ping?.ok == true)
                    val rttMs = when {
                        ping?.ok == true && ping.rttMs > 0L -> ping.rttMs
                        healthy -> PocketHttp.effectiveNetworkRttMs()
                        else -> -1L
                    }
                    AutoRouteProbeOutcome(
                        previous = prevEp,
                        current = curEp,
                        switchedToFaster = switchedToFaster,
                        sameGateway = beforeGw.isNotEmpty() && beforeGw == afterGw,
                        healthy = healthy,
                        reportedChannel = ping?.channel?.takeIf { it.isNotBlank() } ?: curEp?.channel,
                        observedRttMs = rttMs,
                    )
                }
                if (!appInForeground || probeGeneration.get() != gen) return@launch
                val routeChanged = probeOutcome.previous?.channel != probeOutcome.current?.channel ||
                    probeOutcome.previous?.baseUrl != probeOutcome.current?.baseUrl
                if (probeOutcome.healthy) {
                    val resolvedVia = probeOutcome.reportedChannel?.takeIf { it.isNotBlank() }
                        ?: store.get("last_good_channel", "").takeIf { it.isNotBlank() }
                        ?: _state.value.connMeta.via
                    applyProbeConnectionState(
                        connected = true,
                        reportedChannel = resolvedVia,
                        activeEndpointChannel = probeOutcome.current?.channel,
                        observedRttMs = probeOutcome.observedRttMs,
                    )
                    AppLogManager.log(
                        "net_conn",
                        "auto_route_recovered via=$resolvedVia rtt=${probeOutcome.observedRttMs}ms switched=${probeOutcome.switchedToFaster} routeChanged=$routeChanged"
                    )
                }
                val activeSessionId = _state.value.activeSession?.id
                if (probeOutcome.switchedToFaster || routeChanged) {
                    if (shouldReconnectActiveChatAfterProbe(
                            activeSessionId = activeSessionId,
                            forceReconnect = networkRecovered && routeChanged,
                            previousChannel = probeOutcome.previous?.channel,
                            previousBaseUrl = probeOutcome.previous?.baseUrl,
                            currentChannel = probeOutcome.current?.channel,
                            currentBaseUrl = probeOutcome.current?.baseUrl,
                            hasFreshChatStream = directory.hasFreshChatStream(activeSessionId),
                        ) && (!probeOutcome.sameGateway || routeChanged || !directory.hasFreshChatStream(activeSessionId))
                    ) {
                        history.onConnectionChanged()
                    }
                    directory.refreshDirectory(includeTimeline = true)
                } else if (needsAuthoritativeCheck) {
                    directory.refreshDirectory(includeTimeline = true)
                    if (activeSessionId != null && (!directory.hasFreshChatStream(activeSessionId) || currentlyOffline || networkRecovered)) {
                        history.resumeStreamIfActive()
                    }
                }
            }
        }
    }

    fun probeHealth(onResult: (ConnectionProbe) -> Unit) {
        val gen = probeGeneration.incrementAndGet()
        viewModelScope.launch {
            preferredRouteProbe?.join()
            val (previous, report, current, observedRtt) = withContext(Dispatchers.IO) {
                PocketHttp.clearRouteCooldowns()
                val prev = PocketHttp.activeEndpoint(store)
                PocketHttp.probeAndPreferFasterEndpoint(appContext, store)
                val startedMs = android.os.SystemClock.elapsedRealtime()
                val rep = PocketHttp.probeHealth(appContext, store)
                val elapsedMs = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
                val cur = PocketHttp.activeEndpoint(store)
                val rttMs = if (rep.isConnected()) {
                    PocketHttp.effectiveNetworkRttMs().takeIf { it > 0L } ?: elapsedMs
                } else -1L
                listOf(prev, rep, cur, rttMs)
            }
            @Suppress("UNCHECKED_CAST")
            val prevEp = previous as PocketHttp.Endpoint?
            val healthRep = report as ConnectionProbe
            val curEp = current as PocketHttp.Endpoint?
            val rttMs = observedRtt as Long
            if (probeGeneration.get() == gen) {
                if (healthRep.isConnected()) {
                    val resolvedVia = curEp?.channel?.takeIf { it.isNotBlank() }
                        ?: store.get("last_good_channel", "").takeIf { it.isNotBlank() }
                        ?: _state.value.connMeta.via
                    applyProbeConnectionState(
                        connected = true,
                        reportedChannel = resolvedVia,
                        activeEndpointChannel = curEp?.channel,
                        observedRttMs = rttMs,
                    )
                }
                val activeSessionId = _state.value.activeSession?.id
                if (shouldReconnectActiveChatAfterProbe(
                        activeSessionId = activeSessionId,
                        forceReconnect = false,
                        previousChannel = prevEp?.channel,
                        previousBaseUrl = prevEp?.baseUrl,
                        currentChannel = curEp?.channel,
                        currentBaseUrl = curEp?.baseUrl,
                        hasFreshChatStream = directory.hasFreshChatStream(activeSessionId),
                    )
                ) {
                    history.onConnectionChanged()
                }
                directory.refreshDirectory(includeTimeline = true)
            }
            onResult(healthRep)
        }
    }

    // ---- Signed OTA Updates & Hot UI Config ----
    fun checkAppUpdate(manual: Boolean = false) = updates.checkAppUpdate(manual)
    fun fetchUiConfig(source: String = "home_check", forceIgnoreEtag: Boolean = false) =
        updates.fetchUiConfig(source = source, forceIgnoreEtag = forceIgnoreEtag)
    suspend fun checkUiConfigForHome(source: String = "home_backoff"): Boolean =
        updates.fetchUiConfigBlocking(source = source)
    fun beginUiConfigMountAttempt(config: UiRemoteConfig, targetPage: String) =
        updates.beginUiConfigMountAttempt(config, targetPage)
    fun cancelUiConfigMountAttempt(config: UiRemoteConfig? = null) =
        updates.cancelUiConfigMountAttempt(config)
    fun markUiConfigDisplayed(config: UiRemoteConfig, targetPage: String = "home") =
        updates.markUiConfigDisplayed(config, targetPage)
    fun markUiConfigMountFailed(config: UiRemoteConfig, reason: String) = updates.markUiConfigMountFailed(config, reason)
    fun restorePreviousUiVersion() = updates.restorePreviousUiVersion()
    fun restoreBuiltinUiVersion() = updates.restoreBuiltinUiVersion()
    fun followStableUiVersion() = updates.followStableUiVersion()
    fun selectReleaseChannel(channel: ReleaseChannel) {
        if (updates.selectReleaseChannel(channel)) {
            history.onReleaseChannelChanged()
        }
    }
    fun dismissUpdateBanner(versionCode: Long) = updates.dismissBanner(versionCode)
    fun downloadAndInstallUpdate() = updates.downloadAndInstall()
    fun openInstallPermissionSettings() = updates.openInstallPermissionSettings()

    // ---- APM Project Hub (Issues, Ideas, Batch Train & Swarm) ----
    fun refreshProjectHub(silent: Boolean = false) {
        if (_state.value.offlineDemoMode) {
            val nowMs = System.currentTimeMillis()
            _state.update { st ->
                val hydrated = if (st.projectHub.ideas.isEmpty() && st.projectHub.issues.isEmpty() && st.projectHub.missions.isEmpty()) {
                    OfflineDemoPackRepository.projectHub(appContext)
                } else {
                    st.projectHub.copy(
                        loading = false,
                        remoteAvailable = true,
                        sectionErrors = emptyMap(),
                        statusHint = "",
                        lastSyncedMs = nowMs
                    )
                }
                st.copy(projectHub = hydrated)
            }
            if (!silent) {
                val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
                showToast(localized.getString(R.string.demo_chat_stream_ready))
            }
            return
        }
        backlog?.refreshAll(silent) ?: pairedHub.refresh()
    }

    fun refreshProjectHubIfStale(minIntervalMs: Long = 3_000L, silent: Boolean = true) {
        if (_state.value.offlineDemoMode) return
        backlog?.refreshIfStale(minIntervalMs = minIntervalMs, silent = silent)
    }
    fun uploadIssueAttachment(
        uri: Uri,
        preferImage: Boolean,
        onProgress: (Int) -> Unit = {},
        onDone: (PendingAttachmentItem?, String?) -> Unit
    ) {
        val active = backlog
        if (active == null) onDone(null, appContext.localizedString(R.string.hub_att_unavailable))
        else active.uploadIssueAttachment(uri, preferImage, onProgress, onDone)
    }
    fun createIssue(
        project: String,
        title: String,
        desc: String,
        severity: String,
        module: String,
        evidenceRef: String? = null,
        notifyCoordinator: Boolean = false
    ) {
        if (_state.value.offlineDemoMode) {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) return
            val id = "ISS-${offlineDemoEntitySeq.incrementAndGet()}"
            val nowIso = PocketModels.nowIsoUtc()
            val normalizedProject = ProjectCoordinatorStore.normalizeProjectKey(
                project.ifBlank { OfflineDemoShowcaseData.DEMO_PROJECT_GATEWAY }
            )
            val created = BacklogModels.IssueItem(
                id = id,
                project = normalizedProject,
                title = cleanTitle,
                description = desc.trim(),
                severity = severity.trim().ifBlank { "p1" },
                module = module.trim(),
                status = "open",
                evidenceRef = evidenceRef?.trim()?.ifBlank { null },
                dispatchState = "unassigned",
                createdAt = nowIso,
                updatedAt = nowIso,
                notifyCoordinator = notifyCoordinator
            )
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        issues = listOf(created) + st.projectHub.issues,
                        issueDraft = BacklogModels.IssueDraft(project = normalizedProject),
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_issue_logged, id))
            return
        }
        backlog?.createIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)
    }

    fun updateIssueStatus(issueId: String, nextStatus: String) {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        issues = st.projectHub.issues.map { item ->
                            if (item.id == issueId) item.copy(status = nextStatus, updatedAt = nowIso) else item
                        },
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_entry_saved, issueId))
            return
        }
        backlog?.updateIssueStatus(issueId, nextStatus)
    }

    fun updateIssue(
        issueId: String,
        title: String,
        desc: String,
        severity: String,
        module: String,
        status: String?,
        evidenceRef: String?
    ) {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        issues = st.projectHub.issues.map { item ->
                            if (item.id == issueId) {
                                item.copy(
                                    title = title.trim().ifBlank { item.title },
                                    description = desc.trim(),
                                    severity = severity.trim().ifBlank { item.severity },
                                    module = module.trim(),
                                    status = status?.trim()?.ifBlank { null } ?: item.status,
                                    evidenceRef = evidenceRef?.trim()?.ifBlank { null } ?: item.evidenceRef,
                                    updatedAt = nowIso
                                )
                            } else item
                        },
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_entry_saved, issueId))
            return
        }
        backlog?.updateIssue(issueId, title, desc, severity, module, status, evidenceRef)
    }
    fun discussIssue(issue: BacklogModels.IssueItem, origin: HandoffOrigin): String? {
        val st = _state.value
        val allowSession: (PocketModels.SessionItem) -> Boolean = { s ->
            !s.id.startsWith("fixture:") || (st.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(s.id))
        }
        val bindings = ProjectCoordinatorStore.readAll(store)
        val resolvedCoord = ProjectCoordinatorStore.resolveCoordinator(
            projectId = issue.project,
            bindings = bindings,
            sessions = st.sessions,
            fallbackCoordinatorSessionId = issue.coordinatorSessionId,
            fallbackCoordinatorLabel = issue.coordinatorLabel,
            missions = st.projectHub.effectiveMissions()
        )
        val target = resolvedCoord?.sessionId?.let { findOrBuildSessionItem(it) }
            ?: st.activeSession?.takeIf(allowSession)
            ?: st.sessions.firstOrNull { allowSession(it) && it.agent.equals("antigravity", ignoreCase = true) }
            ?: st.sessions.firstOrNull(allowSession)
        if (target == null) return appContext.localizedString(R.string.vm_err_no_coordinator)
        val owner = BacklogModels.resolveIssueAssignee(issue, st.sessions)
        val snippet = ProjectCoordinatorStore.formatIssueHandoffDraft(issue, owner)
        return bringHandoff(issue.id, issue.project, snippet, target, origin)
    }

    private fun bringHandoff(
        id: String, project: String, snippet: String, target: PocketModels.SessionItem, origin: HandoffOrigin
    ): String? {
        val before = sender.loadDraft(target.id)
        if (before.pendingOperationId != null || target.id in _state.value.sendingOperations) {
            return appContext.localizedString(R.string.vm_err_window_awaiting_receipt)
        }
        val existing = _state.value.handoffDrafts[target.id]
        val pending = if (existing?.entryId == id && existing.text == before.text) {
            existing.returningTo(origin)
        } else {
            PendingHandoffDraft.insert(id, project, target.id, origin, before.text, snippet)
        }
        installHandoff(target, before, pending)
        return null
    }

    private fun installHandoff(
        target: PocketModels.SessionItem, before: WorkbenchModels.SessionDraft, pending: PendingHandoffDraft
    ) {
        if (_state.value.activeSession?.id != target.id) openChat(target)
        sender.persistDraft(before.copy(text = pending.text, revision = before.revision + 1,
            updatedAtMs = System.currentTimeMillis()))
        _state.update { it.copy(handoffDrafts = it.handoffDrafts + (target.id to pending)) }
    }

    private fun currentHandoff(expected: PendingHandoffDraft): PendingHandoffDraft? {
        val st = _state.value
        val sid = expected.sessionId
        if (st.activeSession?.id != sid || sid in st.sendingOperations || st.activeDraft.pendingOperationId != null) return null
        return st.handoffDrafts[sid]?.takeIf {
            it.origin.hubKey == expected.origin.hubKey && it.entryId == expected.entryId && it.text == st.activeDraft.text
        }
    }

    private fun removeHandoff(pending: PendingHandoffDraft, restored: String) {
        _state.update { it.copy(handoffDrafts = it.handoffDrafts - pending.sessionId) }
        sender.updateActiveDraft(restored)
    }

    fun undoHandoff(expected: PendingHandoffDraft): HandoffOrigin? {
        val pending = currentHandoff(expected) ?: return null
        removeHandoff(pending, pending.restoredText)
        val previous = pending.origin.previousSessionId
        if (previous == null) closeChat()
        else if (previous != pending.sessionId) findOrBuildSessionItem(previous)?.let(::openChat)
        return pending.origin
    }

    fun moveHandoff(expected: PendingHandoffDraft, target: PocketModels.SessionItem): String? {
        val pending = currentHandoff(expected) ?: return null
        if (target.id == pending.sessionId) return null
        val before = sender.loadDraft(target.id)
        if (before.pendingOperationId != null || target.id in _state.value.sendingOperations) {
            return appContext.localizedString(R.string.vm_err_target_awaiting_receipt)
        }
        val moved = pending.moveTo(target.id, before.text)
        removeHandoff(pending, pending.sourceAfterMove)
        installHandoff(target, before, moved)
        return null
    }

    fun updateIssueDraft(draft: BacklogModels.IssueDraft) {
        if (_state.value.offlineDemoMode) _state.update { it.copy(projectHub = it.projectHub.copy(issueDraft = draft)) }
        else backlog?.updateIssueDraft(draft)
    }
    fun clearIssueDraft() {
        if (_state.value.offlineDemoMode) updateIssueDraft(BacklogModels.IssueDraft())
        else backlog?.clearIssueDraft()
    }
    fun appendIssueDraftAttachment(item: PendingAttachmentItem) = backlog?.appendIssueDraftAttachment(item)
    fun createIdea(project: String, title: String, notes: String, tags: String) {
        if (_state.value.offlineDemoMode) {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) return
            val id = "IDEA-${offlineDemoEntitySeq.incrementAndGet()}"
            val nowIso = PocketModels.nowIsoUtc()
            val normalizedProject = ProjectCoordinatorStore.normalizeProjectKey(
                project.ifBlank { OfflineDemoShowcaseData.DEMO_PROJECT_GATEWAY }
            )
            val parsedTags = tags.split(',', ' ', '，', ';').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
            val created = BacklogModels.IdeaItem(
                id = id,
                project = normalizedProject,
                title = cleanTitle,
                notes = notes.trim(),
                tags = parsedTags,
                status = "inbox",
                createdAt = nowIso,
                updatedAt = nowIso,
                originalText = notes.trim().ifBlank { null }
            )
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        ideas = listOf(created) + st.projectHub.ideas,
                        ideaDraft = BacklogModels.IdeaDraft(project = normalizedProject),
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_idea_logged, id))
            return
        }
        backlog?.createIdea(project, title, notes, tags)
    }
    fun updateIdeaDraft(draft: BacklogModels.IdeaDraft) {
        if (_state.value.offlineDemoMode) _state.update { it.copy(projectHub = it.projectHub.copy(ideaDraft = draft)) }
        else backlog?.updateIdeaDraft(draft)
    }
    fun clearIdeaDraft() {
        if (_state.value.offlineDemoMode) updateIdeaDraft(BacklogModels.IdeaDraft())
        else backlog?.clearIdeaDraft()
    }
    fun appendIdeaDraftAttachment(item: PendingAttachmentItem) = backlog?.appendIdeaDraftAttachment(item)
    fun updateIdeaStatus(ideaId: String, nextStatus: String) {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        ideas = st.projectHub.ideas.map { item ->
                            if (item.id == ideaId) item.copy(status = nextStatus, updatedAt = nowIso) else item
                        },
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_entry_saved, ideaId))
            return
        }
        backlog?.updateIdeaStatus(ideaId, nextStatus)
    }
    fun updateIdea(ideaId: String, title: String, notes: String, tags: String, status: String) {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            val parsedTags = tags.split(',', ' ', '，', ';').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        ideas = st.projectHub.ideas.map { item ->
                            if (item.id == ideaId) {
                                item.copy(
                                    title = title.trim().ifBlank { item.title },
                                    notes = notes.trim(),
                                    tags = parsedTags,
                                    status = status.trim().ifBlank { item.status },
                                    updatedAt = nowIso
                                )
                            } else item
                        },
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_toast_entry_saved, ideaId))
            return
        }
        backlog?.updateIdea(ideaId, title, notes, tags, status)
    }
    fun discussIdea(idea: BacklogModels.IdeaItem, origin: HandoffOrigin): String? {
        val st = _state.value
        val allowSession: (PocketModels.SessionItem) -> Boolean = { s ->
            !s.id.startsWith("fixture:") || (st.offlineDemoMode && WorkbenchFixtures.isOfflineDemoSessionId(s.id))
        }
        val bindings = ProjectCoordinatorStore.readAll(store)
        val resolvedCoord = ProjectCoordinatorStore.resolveCoordinator(
            projectId = idea.project,
            bindings = bindings,
            sessions = st.sessions,
            missions = st.projectHub.effectiveMissions()
        )
        val target = resolvedCoord?.sessionId?.let { findOrBuildSessionItem(it) }
            ?: st.activeSession?.takeIf(allowSession)
            ?: st.sessions.firstOrNull { allowSession(it) && it.agent.equals("antigravity", ignoreCase = true) }
            ?: st.sessions.firstOrNull(allowSession)
        if (target == null) return appContext.localizedString(R.string.vm_err_no_coordinator)
        val snippet = ProjectCoordinatorStore.formatIdeaHandoffDraft(idea)
        return bringHandoff(idea.id, idea.project, snippet, target, origin)
    }
    fun promoteIdeaToIssue(idea: BacklogModels.IdeaItem) {
        if (_state.value.offlineDemoMode) {
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            val existingPromoted = idea.promotedTo?.takeIf { it.isNotBlank() }
            if (existingPromoted != null) {
                showToast(localized.getString(R.string.hub_toast_idea_already_promoted, existingPromoted))
                return
            }
            val newIssueId = "ISS-${offlineDemoEntitySeq.incrementAndGet()}"
            val nowIso = PocketModels.nowIsoUtc()
            val promotedIssue = BacklogModels.IssueItem(
                id = newIssueId,
                project = idea.project,
                title = idea.title,
                description = idea.notes,
                severity = "p1",
                status = "open",
                sourceRef = idea.id,
                dispatchState = "unassigned",
                createdAt = nowIso,
                updatedAt = nowIso
            )
            _state.update { st ->
                st.copy(
                    projectHub = st.projectHub.copy(
                        issues = listOf(promotedIssue) + st.projectHub.issues,
                        ideas = st.projectHub.ideas.map { item ->
                            if (item.id == idea.id) item.copy(status = "planned", promotedTo = newIssueId, updatedAt = nowIso) else item
                        },
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            showToast(localized.getString(R.string.hub_toast_idea_promoted, newIssueId))
            return
        }
        backlog?.promoteIdeaToIssue(idea)
    }
    fun settleMission(missionId: String, memberIds: List<String>? = null, archiveSession: Boolean = false) {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            var settledCount = 0
            _state.update { st ->
                val nextMissions = st.projectHub.missions.map { mission ->
                    if (mission.missionId != missionId) return@map mission
                    val targetSet = memberIds?.toSet()
                    val nextMembers = mission.members.map { m ->
                        val targeted = targetSet == null || m.memberId in targetSet
                        if (targeted && m.state != "ended") {
                            settledCount++
                            m.copy(state = "ended", stateReason = "completed", outcome = "completed", actions = emptyList())
                        } else m
                    }
                    val counts = BacklogModels.MissionCounts(
                        total = nextMembers.size,
                        working = nextMembers.count { it.state == "working" },
                        standby = nextMembers.count { it.state == "standby" },
                        attention = nextMembers.count { it.state == "attention" },
                        ended = nextMembers.count { it.state == "ended" }
                    )
                    val nextState = when {
                        counts.attention > 0 -> "attention"
                        counts.working > 0 -> "working"
                        counts.standby > 0 -> "standby"
                        else -> "ended"
                    }
                    mission.copy(
                        state = nextState,
                        counts = counts,
                        canSettleAll = counts.standby > 0,
                        eligibleSettleCount = counts.standby,
                        updatedAt = nowIso,
                        members = nextMembers
                    )
                }
                st.copy(
                    projectHub = st.projectHub.copy(
                        missions = nextMissions,
                        missionSummary = BacklogModels.computeMissionSummary(nextMissions),
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(
                if (settledCount > 0) localized.getString(R.string.hub_mission_settled_count, settledCount)
                else localized.getString(R.string.hub_mission_already_settled)
            )
            return
        }
        backlog?.settleMission(missionId, memberIds, archiveSession)
    }
    fun haltMission(missionId: String, memberIds: List<String>, mode: String = "pause", reason: String = "手机端操作急停") {
        if (_state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            val targetSet = memberIds.toSet()
            _state.update { st ->
                val nextMissions = st.projectHub.missions.map { mission ->
                    if (mission.missionId != missionId) return@map mission
                    val nextMembers = mission.members.map { m ->
                        if (m.memberId in targetSet && m.state != "ended") {
                            m.copy(
                                state = "standby",
                                stateReason = "paused",
                                actions = listOf("settle")
                            )
                        } else m
                    }
                    val counts = BacklogModels.MissionCounts(
                        total = nextMembers.size,
                        working = nextMembers.count { it.state == "working" },
                        standby = nextMembers.count { it.state == "standby" },
                        attention = nextMembers.count { it.state == "attention" },
                        ended = nextMembers.count { it.state == "ended" }
                    )
                    val nextState = when {
                        counts.attention > 0 -> "attention"
                        counts.working > 0 -> "working"
                        counts.standby > 0 -> "standby"
                        else -> "ended"
                    }
                    mission.copy(
                        state = nextState,
                        counts = counts,
                        canSettleAll = counts.standby > 0,
                        eligibleSettleCount = counts.standby,
                        updatedAt = nowIso,
                        members = nextMembers
                    )
                }
                st.copy(
                    projectHub = st.projectHub.copy(
                        missions = nextMissions,
                        missionSummary = BacklogModels.computeMissionSummary(nextMissions),
                        lastSyncedMs = System.currentTimeMillis()
                    )
                )
            }
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            showToast(localized.getString(R.string.hub_mission_halted_locked))
            return
        }
        backlog?.haltMission(missionId, memberIds, mode, reason)
    }

    private fun handleOfflineDemoSlashExecute(intent: SlashIntent) {
        val st = _state.value
        val active = st.activeSession ?: return
        if (!st.offlineDemoMode || active.id != intent.sid) return
        val cmdName = intent.name.trim().lowercase(Locale.ROOT)
        val argsText = intent.body.optJSONObject("args")?.optString("text", "").orEmpty().trim()
        val nowIso = PocketModels.nowIsoUtc()
        val nowMs = System.currentTimeMillis()
        val isZh = OfflineDemoPackRepository.resolveLocaleKey(appContext) == "zh"

        if (cmdName == "goal") {
            val objective = argsText.ifBlank { active.displayTitle }
            val newGoal = RunProgressModels.RunGoal(
                id = "goal-demo-${offlineDemoEntitySeq.incrementAndGet()}",
                title = objective,
                detail = objective,
                status = "active",
                mode = "long_goal",
                startedAt = nowIso,
                updatedAt = nowIso,
                source = "demo_goal"
            )
            val steps = OfflineDemoShowcaseData.newDemoGoalSteps(objective, isZh)
            val previousActive = st.sessionGoal?.takeIf { isServerGoalActive(it) }?.copy(
                status = "completed",
                updatedAt = nowIso,
                completedAt = nowIso
            )
            val nextPast = if (previousActive != null) {
                RunProgressModels.dedupePastGoals(listOf(previousActive) + st.sessionPastGoals, limit = 5)
            } else {
                st.sessionPastGoals
            }
            val nextProgress = (st.runProgress ?: RunProgressModels.RunProgressSnapshot(
                schemaVersion = 2,
                platform = active.agent,
                turnId = "demo-goal-turn-${offlineDemoEntitySeq.incrementAndGet()}",
                status = "running",
                turnStartedAt = nowIso,
                lastEventAt = nowIso,
                updatedAt = nowIso,
                sessionId = active.id
            )).copy(
                status = "running",
                phase = "execution",
                headline = objective,
                focus = steps.firstOrNull { it.isInProgress }?.title ?: objective,
                goal = newGoal,
                pastGoals = nextPast,
                steps = steps,
                updatedAt = nowIso,
                lastEventAt = nowIso,
                hasGoalField = true
            )
            _state.update { cur ->
                if (cur.activeSession?.id != active.id) cur
                else cur.copy(
                    chatStatus = "running",
                    sessionGoal = newGoal,
                    sessionPastGoals = nextPast,
                    runProgress = nextProgress,
                    planSteps = steps.map { WorkbenchModels.PlanStepItem(it.id, it.title, it.status) }
                )
            }
            return
        }

        if (cmdName == "compact") {
            _state.update { cur ->
                if (cur.activeSession?.id != active.id) cur
                else {
                    val ctx = cur.sessionContext
                    val nextCtx = ctx?.copy(
                        inputTokens = ctx.inputTokens?.let { (it * 65L) / 100L },
                        compactionCount = (ctx.compactionCount ?: 0) + 1,
                        lastCompactedAt = nowIso
                    )
                    cur.copy(sessionContext = nextCtx)
                }
            }
        }

        val userCmdText = if (argsText.isNotEmpty()) "/$cmdName $argsText" else "/$cmdName"
        val replyText = OfflineDemoPackRepository.slashCommandReply(cmdName, argsText, appContext)
        history.appendOfflineDemoMessage(
            active.id,
            JSONObject().apply {
                put("id", "demo-slash-u-${UUID.randomUUID()}")
                put("role", "user")
                put("text", userCmdText)
                put("createdAt", nowIso)
                put("timestampMs", nowMs)
                put("status", "final")
            }
        )
        history.appendOfflineDemoMessage(
            active.id,
            JSONObject().apply {
                put("id", "demo-slash-a-${UUID.randomUUID()}")
                put("role", "assistant")
                put("text", replyText)
                put("createdAt", PocketModels.nowIsoUtc())
                put("timestampMs", System.currentTimeMillis())
                put("status", "final")
            }
        )
        val refreshedMap = history.buildMapData(active.id)
        _state.update { cur ->
            if (cur.activeSession?.id != active.id) cur
            else cur.copy(mapData = refreshedMap, justSentNonce = cur.justSentNonce + 1L)
        }
    }

    // ---- AI Studio Live Controls & XML Tag Rules (IDEA-009 / IDEA-010) ----
    fun fetchAiStudioConfig() {
        val sid = _state.value.activeSession?.id ?: return
        _state.update { it.copy(aiStudioConfigLoading = true) }
        aiStudio.fetchStudioConfig(sid) { loaded ->
            _state.update { st ->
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
        val sid = _state.value.activeSession?.id ?: return
        _state.update { it.copy(aiStudioConfigSaving = true) }
        aiStudio.patchStudioConfig(sid, before, after) { ok ->
            _state.update { st ->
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
        action: AiStudioTurnAction,
        turnIndex: Int,
        text: String? = null,
        onDone: (Boolean) -> Unit = {}
    ) {
        val sid = _state.value.activeSession?.id ?: return
        aiStudio.performTurnAction(sid, action, turnIndex, text) { ok ->
            onDone(ok)
            if (ok) {
                fetchSessionMapAndLatest(sid)
            }
        }
    }

    fun saveXmlTagRules(rules: List<XmlTagRule>) {
        userModifiedPrefs.add("xml_tag_rules")
        _state.update { it.copy(xmlTagRules = rules) }
        viewModelScope.launch(prefDispatcher) { runCatching { RichTagParser.saveRules(store, rules) } }
        showToast(appContext.localizedString(R.string.vm_toast_xml_rules_saved))
    }

    fun resetXmlTagRules() {
        userModifiedPrefs.add("xml_tag_rules")
        _state.update { it.copy(xmlTagRules = RichTagParser.DEFAULT_RULES) }
        viewModelScope.launch(prefDispatcher) { runCatching { RichTagParser.saveRules(store, RichTagParser.DEFAULT_RULES) } }
        showToast(appContext.localizedString(R.string.vm_toast_xml_rules_reset))
    }

    // ---- Developer Architecture View (ISS-029 Phase 2) ----
    fun setDeveloperArchitectureEnabled(enabled: Boolean) = architecture.setDeveloperEnabled(enabled)
    fun refreshArchitecture(forceRefresh: Boolean = true) = architecture.fetchManifest(forceRefresh = forceRefresh)
    fun setArchitectureAudience(audience: ArchitectureModels.Audience) = architecture.setAudience(audience)
    fun selectArchitectureSection(sectionId: String) = architecture.selectSection(sectionId)
}

internal data class ReconnectMetaUpdate(
    val online: Boolean,
    val stale: Boolean,
    val via: String,
    val observedAt: String,
    val rttMs: Long,
)

internal fun resolveReconnectMetaUpdate(
    connected: Boolean,
    reportedChannel: String?,
    activeEndpointChannel: String?,
    previousVia: String,
    observedRttMs: Long,
    previousRttMs: Long,
    observedAt: String,
): ReconnectMetaUpdate {
    val resolvedVia = reportedChannel?.trim().orEmpty()
        .ifBlank { activeEndpointChannel?.trim().orEmpty() }
        .ifBlank { previousVia.trim() }
        .ifBlank { "lan" }
    val resolvedRttMs = if (connected && observedRttMs > 0L) observedRttMs else previousRttMs
    return ReconnectMetaUpdate(
        online = connected,
        stale = !connected,
        via = resolvedVia,
        observedAt = observedAt,
        rttMs = resolvedRttMs,
    )
}

internal fun shouldReconnectActiveChatAfterProbe(
    activeSessionId: String?,
    forceReconnect: Boolean,
    previousChannel: String?,
    previousBaseUrl: String?,
    currentChannel: String?,
    currentBaseUrl: String?,
    hasFreshChatStream: Boolean,
): Boolean {
    val routeChanged = previousChannel != currentChannel || previousBaseUrl != currentBaseUrl
    if (routeChanged) return true
    if (activeSessionId.isNullOrBlank()) return false
    return forceReconnect || !hasFreshChatStream
}

internal fun shouldTriggerAuthoritativeAutoRecovery(
    networkRecovered: Boolean,
    currentlyOffline: Boolean,
    rttMs: Long,
    fromForegroundResume: Boolean,
): Boolean = networkRecovered ||
    currentlyOffline ||
    fromForegroundResume ||
    rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS
