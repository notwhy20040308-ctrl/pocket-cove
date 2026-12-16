@file:JvmName("AgentPocketViewModelKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.app.Application
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import java.io.File
import kotlinx.coroutines.launch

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
    val projectHub: BacklogModels.ProjectHubState,
    val architecture: ArchitectureModels.UiState,
    val xmlTagRules: List<XmlTagRule>,
    val richMediaCacheQuotaMb: Int,
    val richMediaCacheUsedBytes: Long,
    val richMediaVideoCacheQuotaMb: Int = RichMediaVideoCacheQuota.DEFAULT.mb,
    val richMediaImageCacheUsedBytes: Long = richMediaCacheUsedBytes,
    val richMediaVideoCacheUsedBytes: Long = 0L,
    val sessionCacheRetentionDays: Int,
    val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview> = emptyMap(),
    val hasPairedHost: Boolean = false,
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
    val keepVideoQuota = RichMediaVideoCacheQuota.STORE_KEY in userModifiedPrefs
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
        directoryAccounts = if (allowCachedDirectory && current.directoryAccounts.isEmpty()) hydrated.directoryAccounts else current.directoryAccounts,
        serverTimelineSupported = if (allowCachedDirectory) hydrated.serverTimelineSupported else current.serverTimelineSupported,
        statusLine = if (allowCachedDirectory) hydrated.statusLine else current.statusLine,
        appUpdate = hydrated.initUpdate.appUpdate,
        usageHeatmap = hydrated.usageHeatmap,
        usageRecap = hydrated.usageRecap,
        projectHub = hydrated.projectHub,
        architecture = hydrated.architecture,
        xmlTagRules = if (keepXml) current.xmlTagRules else hydrated.xmlTagRules,
        richMediaCacheQuotaMb = if (keepQuota) current.richMediaCacheQuotaMb else hydrated.richMediaCacheQuotaMb,
        richMediaCacheUsedBytes = hydrated.richMediaCacheUsedBytes,
        richMediaVideoCacheQuotaMb = if (keepVideoQuota) current.richMediaVideoCacheQuotaMb else hydrated.richMediaVideoCacheQuotaMb,
        richMediaImageCacheUsedBytes = hydrated.richMediaImageCacheUsedBytes,
        richMediaVideoCacheUsedBytes = hydrated.richMediaVideoCacheUsedBytes,
        sessionCacheRetentionDays = if (keepRetention) current.sessionCacheRetentionDays else hydrated.sessionCacheRetentionDays,
        hasPairedHost = current.hasPairedHost || hydrated.hasPairedHost,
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

internal fun buildInitialFirstFrameState(app: Application, appearanceMirror: SharedPreferences?): AgentPocketUiState {
    val prefs = appearanceMirror
    val isDebuggable = runCatching {
        app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }.getOrDefault(false)
    val (verName, verCode, _) = runCatching { AppUpdater.currentAppInfo(app.applicationContext) }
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

internal fun SharedPreferences?.syncAppearanceMirror(
    night: Boolean? = null,
    palette: String? = null,
    skinId: String? = null,
    streamPace: StreamingRenderPacer.PacePreset? = null,
    edgeLeft: Boolean? = null,
    bubbles: Boolean? = null,
    useMap: Boolean? = null
) {
    val prefs = this ?: return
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
