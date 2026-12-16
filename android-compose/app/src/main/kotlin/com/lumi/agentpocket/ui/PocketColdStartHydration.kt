package com.lumi.agentpocket

import android.app.Application
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import com.lumi.agentpocket.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun startColdHydration(
    app: Application,
    scope: CoroutineScope,
    state: MutableStateFlow<AgentPocketUiState>,
    store: PocketStore,
    updates: AppUpdateController,
    sender: SessionSendController,
    directory: WorkbenchDirectoryController,
    aux: SessionAuxController,
    backlog: BacklogController,
    architecture: ArchitectureController,
    richMediaCache: RichMediaCache,
    appearanceMirror: SharedPreferences?,
    userModifiedPrefs: Set<String>,
    initReady: CompletableDeferred<Unit>,
    pairingTriggered: () -> Boolean,
    onReady: (Int, String, List<PocketModels.SessionItem>) -> Unit,
) {
    val appContext = app.applicationContext
    val isDebuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    // The Activity resumes during cold start. A transport reconnect keeps this host's SQLite cache valid.
    val initSettingsGeneration = directory.accountConnectionGeneration
    scope.launch(Dispatchers.IO) {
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
            val cachedHub = backlog.loadInitialCache()
            val initArchitecture = architecture.loadInitialState()
            val savedXmlTagRules = RichTagParser.loadRules(store)
            val savedRichMediaQuota = RichMediaCacheQuota.parse(store.get(RichMediaCacheQuota.STORE_KEY, "192"))
            val savedVideoCacheQuota = RichMediaVideoCacheQuota.parse(store.get(RichMediaVideoCacheQuota.STORE_KEY, "128"))
            if (RichMediaCacheQuota.STORE_KEY !in userModifiedPrefs) {
                richMediaCache.setQuotaBytes(savedRichMediaQuota.bytes)
            }
            if (RichMediaVideoCacheQuota.STORE_KEY !in userModifiedPrefs) {
                richMediaCache.setVideoQuotaBytes(savedVideoCacheQuota.bytes)
            }
            val initialRichMediaUsage = richMediaCache.usageSnapshot()
            val savedSessionCacheRetention = SessionCacheRetention.fromDays(store.getSessionCacheRetentionDays())
            val hasPairedHost = PairedHostRegistry(appContext).computeHasPairedHost(store)

            val modifiedSnapshot = synchronized(userModifiedPrefs) { userModifiedPrefs.toSet() }
            appearanceMirror.syncAppearanceMirror(
                night = if ("theme_night" in modifiedSnapshot) null else night,
                palette = if ("theme_palette" in modifiedSnapshot) null else palette,
                skinId = if ("active_skin_id" in modifiedSnapshot) null else savedSkinId,
                streamPace = if ("stream_render_pace" in modifiedSnapshot) null else streamPace,
                edgeLeft = if (IDEA_PANEL_SIDE_KEY in modifiedSnapshot) null else savedEdgeHandleLeft,
                bubbles = if ("dir_use_bubbles" in modifiedSnapshot) null else bubbles,
                useMap = if ("chat_use_map" in modifiedSnapshot) null else useMap
            )

            val allowCachedDir = !pairingTriggered() && directory.accountConnectionGeneration == initSettingsGeneration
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
                projectHub = cachedHub,
                architecture = initArchitecture,
                xmlTagRules = savedXmlTagRules,
                richMediaCacheQuotaMb = savedRichMediaQuota.mb,
                richMediaCacheUsedBytes = initialRichMediaUsage.totalBytes,
                richMediaVideoCacheQuotaMb = savedVideoCacheQuota.mb,
                richMediaImageCacheUsedBytes = initialRichMediaUsage.imageBytes,
                richMediaVideoCacheUsedBytes = initialRichMediaUsage.videoBytes,
                sessionCacheRetentionDays = savedSessionCacheRetention.days,
                directoryAccounts = cachedDir.directoryAccounts,
                hasPairedHost = hasPairedHost,
            )
            state.update { cur ->
                val curModified = synchronized(userModifiedPrefs) { userModifiedPrefs.toSet() }
                val curAllowDir = allowCachedDir && !pairingTriggered() &&
                    directory.accountConnectionGeneration == initSettingsGeneration && cur.connMeta.observedAt.isEmpty()
                mergeColdStartHydration(cur, hydrated, curModified, curAllowDir)
            }
            runCatching { store.pruneUnusedSessionCaches() }
        } finally {
            initReady.complete(Unit)
        }
        withContext(Dispatchers.Main.immediate) {
            onReady(initSettingsGeneration, savedActiveSid, cachedSessions)
        }
    }
}
