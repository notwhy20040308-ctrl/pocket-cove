package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

@Stable
internal interface PocketUiStateSlices {
    val directorySlice: StateFlow<DirectorySlice>
    val chatStreamSlice: StateFlow<ChatStreamSlice>
    val composerSlice: StateFlow<ComposerSlice>
    val runProgressSlice: StateFlow<RunProgressSlice>
    val chromeSettingsSlice: StateFlow<ChromeSettingsSlice>
    val modalsHubSlice: StateFlow<ModalsHubSlice>
}

@Stable
internal data class DirectorySlice(
    val perspective: String = "platform",
    val lastHomePerspective: String = "platform",
    val platformFilter: String = "all",
    val availableWorkspaces: List<String> = emptyList(),
    val creatingSession: Boolean = false,
    val archivingSessionIds: Set<String> = emptySet(),
    val statusLine: String = "正在连接电脑中枢…",
    val rttMs: Long = -1L,
    val connMeta: ConnectionProjection = ConnectionProjection(online = true, stale = false, via = "direct_mtls"),
    val sessions: List<SessionProjection> = emptyList(),
    val hasMoreSessions: Boolean = false,
    val loadingMoreSessions: Boolean = false,
    val totalSessionCount: Int = 0,
    val sessionSearchQuery: String = "",
    val sessionSearchRemoteResults: List<SessionProjection> = emptyList(),
    val sessionSearchLoading: Boolean = false,
    val selectableProjects: Set<String> = emptySet(),
    val projectEditingSupported: Boolean = false,
    val projects: List<TimelineModel.ProjectGroup> = emptyList(),
    val sharedChanges: List<WorkbenchModels.SharedChangeItem> = emptyList(),
    val platformSchedules: List<WorkbenchModels.PlatformScheduleItem> = emptyList(),
    val draftSessionIds: Set<String> = emptySet(),
    val serverTimelineSupported: Boolean = false,
    val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview> = emptyMap(),
    val savedHeroId: String = "",
)

@Stable
internal data class ChatStreamSlice(
    val activeSession: SessionProjection? = null,
    val sessionBackStackDepth: Int = 0,
    val currentTurnId: String = "",
    val useMapMode: Boolean = false,
    val landscapeMap: Boolean = false,
    val mapData: PocketModels.ConversationMapData = PocketModels.ConversationMapData(),
    val browserViewport: BrowserViewport? = null,
    val chatStatus: String = "idle",
    val chatStatusExtra: String = "",
    val streamCursorStatus: String = "",
    val streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE,
    val hasOlderMessages: Boolean = false,
    val loadingHistory: Boolean = false,
    val loadingHistoryHint: String = "",
    val chatMessageSearch: ChatRemoteSearchState = ChatRemoteSearchState(),
    val justSentNonce: Long = 0L,
    val chatOpenNonce: Long = 0L,
    val turnWriteRevision: Long = 0L,
    val chatLoadedNonce: Long = 0L,
    val nativeTurnWrites: NativeTurnWritePublication? = null,
    val connOnline: Boolean = true,
    val connStale: Boolean = false,
)

@Immutable
internal data class ComposerSlice(
    val activeSessionId: String? = null,
    val activeDraft: WorkbenchModels.SessionDraft = WorkbenchModels.SessionDraft(""),
    val handoffDrafts: Map<String, PendingHandoffDraft> = emptyMap(),
    val steerConflict: String? = null,
    val liveSteerAvailable: Boolean = false,
    val liveSendModes: WorkbenchModels.SendModesSnapshot? = null,
    val slashHint: SlashCatalogHint? = null,
    val pendingAttachments: List<ComposerAttachment> = emptyList(),
    val pendingAttachmentsBySession: Map<String, List<ComposerAttachment>> = emptyMap(),
    val sendingOperations: Map<String, String> = emptyMap(),
    val sending: Boolean = false,
    val sendingOperationId: String? = null,
    val sendControls: WorkbenchModels.SendControlMatrix = WorkbenchModels.resolveSendControls(
        capabilities = null,
        writable = false,
        online = true,
        chatStatus = "idle",
        currentTurnId = "",
        liveSteerAvailable = false,
        sendModes = null,
        isSecondarySession = false,
        hasLiveRunProgress = false
    ),
    val queuedOperations: List<QueuedOperationItem> = emptyList(),
    val busyQueuedOperations: Map<String, String> = emptyMap(),
) {
    fun isSending(sessionId: String?): Boolean =
        !sessionId.isNullOrBlank() && sessionId in sendingOperations

    fun pendingAttachmentsFor(sessionId: String?): List<ComposerAttachment> {
        if (sessionId.isNullOrBlank()) return emptyList()
        return if (activeSessionId == sessionId) {
            pendingAttachments
        } else {
            pendingAttachmentsBySession[sessionId].orEmpty()
        }
    }
}

@Stable
internal data class RunProgressSlice(
    val activeSessionId: String? = null,
    val liveTools: List<LiveToolActivity> = emptyList(),
    val planSteps: List<WorkbenchModels.PlanStepItem> = emptyList(),
    val runProgress: RunProgressModels.RunProgressSnapshot? = null,
    val lastCompletedRunProgress: RunProgressModels.RunProgressSnapshot? = null,
    val sessionGoal: RunProgressModels.RunGoal? = null,
    val sessionCanClearGoal: Boolean = false,
    val clearingSessionGoal: Boolean = false,
    val sessionPastGoals: List<RunProgressModels.RunGoal> = emptyList(),
    val scheduledTasks: SessionScheduledTasks? = null,
    val sessionContext: WorkbenchModels.SessionContextSnapshot? = null,
    val accountQuota: WorkbenchModels.AccountQuotaOverview? = null,
    val telemetryLabel: String = "⚡",
    val lastTelemetry: JSONObject? = null,
)

@Immutable
internal data class ChromeSettingsSlice(
    val nightMode: Boolean = false,
    val activeSkinId: String = "liquid_glass",
    val paperJournal: Boolean = false,
    val themePalette: String = "mint",
    val streamPacePreset: StreamingRenderPacer.PacePreset = StreamingRenderPacer.PacePreset.BALANCED,
    val edgeHandleLeft: Boolean = false,
    val mainTab: String = "agents",
    val useBubbleCanvas: Boolean = true,
    val fixtureScenario: WorkbenchModels.FixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
    val demoTools: Boolean = false,
    val offlineDemoMode: Boolean = false,
    val toastMessage: String? = null,
    val releaseChannel: ReleaseChannel = ReleaseChannel.REL,
    val devChannelNotice: String = "",
    val appUpdate: AppUpdater.AppUpdateUiState = AppUpdater.AppUpdateUiState(),
    val uiConfig: UiRemoteConfig = UiRemoteConfig(),
    val uiRelease: UiReleaseUiState = UiReleaseUiState(),
    val xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    val richMediaCacheQuotaMb: Int = RichMediaCacheQuota.DEFAULT.mb,
    val richMediaCacheUsedBytes: Long = 0L,
    val sessionCacheRetentionDays: Int = SessionCacheRetention.DEFAULT.days,
    val connMeta: ConnectionProjection = ConnectionProjection(online = true, stale = false, via = "direct_mtls"),
)

@Stable
internal data class ModalsHubSlice(
    val fridgeSheetOpen: Boolean = false,
    val remoteOutline: List<SessionCapabilities.OutlineAnchor>? = null,
    val outlineLoading: Boolean = false,
    val modelSettings: SessionCapabilities.ModelSettingsState? = null,
    val modelSettingsLoading: Boolean = false,
    val modelSettingsSaving: Boolean = false,
    val modelSettingsConflict: String? = null,
    val modelSettingsError: String? = null,
    val sessionTelemetry: SessionTelemetryModels.SessionTelemetrySnapshot? = null,
    val sessionTelemetryLoading: Boolean = false,
    val sessionTelemetryLoadingMore: Boolean = false,
    val sessionTelemetryError: String? = null,
    val sessionTelemetryAgentScope: String = "all",
    val fridgeSubTab: String = "items",
    val fridgeFilter: String = "",
    val fridgeQuery: String = "",
    val fridgeSyncing: Boolean = false,
    val fridgeStatus: String = "读取本机缓存",
    val fridgeView: JSONObject = JSONObject(),
    val fridgeCapabilities: JSONObject? = null,
    val fridgeQueueCount: Int = 0,
    val usageHeatmap: UsageHeatmapSnapshot? = null,
    val usageHeatmapLoading: Boolean = false,
    val usageHeatmapError: String? = null,
    val usageRecap: UsageRecapSnapshot? = null,
    val usageRecapPeriod: String = "day",
    val usageRecapLoading: Boolean = false,
    val usageRecapError: String? = null,
    val usageRecapUnsupported: Boolean = false,
    val projectHub: BacklogModels.ProjectHubState = BacklogModels.ProjectHubState(),
    val architecture: ArchitectureModels.UiState = ArchitectureModels.UiState(),
    val aiStudioConfig: AiStudioConfigState? = null,
    val aiStudioConfigLoading: Boolean = false,
    val aiStudioConfigSaving: Boolean = false,
)

private fun connectionProjectionChanged(a: PocketModels.ConnectionMeta, b: PocketModels.ConnectionMeta): Boolean =
    a !== b && (a.online != b.online || a.stale != b.stale || a.via != b.via)

private fun AgentPocketUiState.projectedActiveSession(): SessionProjection? = activeSession?.let { item ->
    val row = item.forTheme()
    val pending = pendingPins[item.id]
    val pin = (pending ?: pinRow(item.id) ?: item).forTheme()
    row.copy(
        pinPending = pending != null,
        pinned = pin.pinned,
        pinnedAt = pin.pinnedAt,
        pinSource = pin.pinSource,
        capabilities = if (pending == null && "pin" in pin.capabilities) row.capabilities + "pin" else row.capabilities - "pin"
    )
}

private fun activeSessionPinChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean {
    val prevId = prev.activeSession?.id
    val nextId = next.activeSession?.id
    if (prevId != nextId) return true
    if (nextId == null) return false
    if (prev.activePinRow !== next.activePinRow) return true
    if (prev.pendingPins !== next.pendingPins && prev.pendingPins[nextId] !== next.pendingPins[nextId]) return true
    if (prev.sessions !== next.sessions) {
        val prevPin = prev.pinRow(nextId)
        val nextPin = next.pinRow(nextId)
        if (prevPin !== nextPin) {
            val prevRaw = prevPin?.raw
            val nextRaw = nextPin?.raw
            if (prevRaw?.optBoolean("pinned") != nextRaw?.optBoolean("pinned") ||
                prevRaw?.takeUnless { it.isNull("pinnedAt") }?.optString("pinnedAt") !=
                nextRaw?.takeUnless { it.isNull("pinnedAt") }?.optString("pinnedAt") ||
                prevRaw?.optString("pinSource", "none") != nextRaw?.optString("pinSource", "none") ||
                prevPin?.canSetPin != nextPin?.canSetPin
            ) {
                return true
            }
        }
    }
    return false
}

internal fun AgentPocketUiState.toDirectorySlice(): DirectorySlice = DirectorySlice(
    perspective = perspective,
    lastHomePerspective = lastHomePerspective,
    platformFilter = platformFilter,
    availableWorkspaces = availableWorkspaces,
    creatingSession = creatingSession,
    archivingSessionIds = archivingSessionIds,
    statusLine = statusLine,
    rttMs = rttMs,
    connMeta = connMeta.forTheme(),
    sessions = (pendingPins.values + sessions).distinctBy { it.id }.map { item ->
        val row = item.forTheme()
        if (item.id in pendingPins) row.copy(pinPending = true, capabilities = row.capabilities - "pin") else row
    },
    hasMoreSessions = hasMoreSessions,
    loadingMoreSessions = loadingMoreSessions,
    totalSessionCount = totalSessionCount,
    sessionSearchQuery = sessionSearchQuery,
    sessionSearchRemoteResults = sessionSearchRemoteResults.map { it.forTheme() },
    sessionSearchLoading = sessionSearchLoading,
    selectableProjects = selectableProjects,
    projectEditingSupported = projectEditingSupported,
    projects = projects,
    sharedChanges = sharedChanges,
    platformSchedules = platformSchedules,
    draftSessionIds = draftSessionIds,
    serverTimelineSupported = serverTimelineSupported,
    directoryAccounts = directoryAccounts,
    savedHeroId = savedHeroId,
)

internal fun AgentPocketUiState.toChatStreamSlice(): ChatStreamSlice = ChatStreamSlice(
    activeSession = projectedActiveSession(),
    sessionBackStackDepth = sessionBackStackDepth,
    currentTurnId = currentTurnId,
    useMapMode = useMapMode,
    landscapeMap = landscapeMap,
    mapData = mapData,
    browserViewport = browserViewport,
    chatStatus = chatStatus,
    chatStatusExtra = chatStatusExtra,
    streamCursorStatus = streamCursorStatus,
    streamCursorNotice = streamCursorNotice,
    hasOlderMessages = hasOlderMessages,
    loadingHistory = loadingHistory,
    loadingHistoryHint = loadingHistoryHint,
    chatMessageSearch = chatMessageSearch,
    justSentNonce = justSentNonce,
    chatOpenNonce = chatOpenNonce,
    turnWriteRevision = turnWriteRevision,
    chatLoadedNonce = chatLoadedNonce,
    nativeTurnWrites = nativeTurnWrites,
    connOnline = connMeta.online,
    connStale = connMeta.stale,
)

internal fun AgentPocketUiState.toComposerSlice(): ComposerSlice = ComposerSlice(
    activeSessionId = activeSession?.id,
    activeDraft = activeDraft,
    handoffDrafts = handoffDrafts,
    steerConflict = steerConflict,
    liveSteerAvailable = liveSteerAvailable,
    liveSendModes = liveSendModes,
    slashHint = slashHint,
    pendingAttachments = pendingAttachments.map { it.toComposerAttachment() },
    pendingAttachmentsBySession = pendingAttachmentsBySession.mapValues { (_, items) ->
        items.map { it.toComposerAttachment() }
    },
    sendingOperations = sendingOperations,
    sending = sending,
    sendingOperationId = sendingOperations[activeSession?.id],
    sendControls = currentSendControls(),
    queuedOperations = queuedOperations,
    busyQueuedOperations = busyQueuedOperations,
)

internal fun AgentPocketUiState.toRunProgressSlice(): RunProgressSlice = RunProgressSlice(
    activeSessionId = activeSession?.id,
    liveTools = liveTools,
    planSteps = planSteps,
    runProgress = runProgress,
    lastCompletedRunProgress = lastCompletedRunProgress,
    sessionGoal = sessionGoal,
    sessionCanClearGoal = sessionCanClearGoal,
    clearingSessionGoal = clearingSessionGoal,
    sessionPastGoals = sessionPastGoals,
    scheduledTasks = scheduledTasks,
    sessionContext = sessionContext,
    accountQuota = accountQuota,
    telemetryLabel = telemetryLabel,
    lastTelemetry = lastTelemetry,
)

internal fun AgentPocketUiState.toChromeSettingsSlice(): ChromeSettingsSlice = ChromeSettingsSlice(
    nightMode = nightMode,
    activeSkinId = activeSkinId,
    paperJournal = paperJournal,
    themePalette = themePalette,
    streamPacePreset = streamPacePreset,
    edgeHandleLeft = edgeHandleLeft,
    mainTab = mainTab,
    useBubbleCanvas = useBubbleCanvas,
    fixtureScenario = fixtureScenario,
    demoTools = demoTools,
    offlineDemoMode = offlineDemoMode,
    toastMessage = toastMessage,
    releaseChannel = releaseChannel,
    devChannelNotice = devChannelNotice,
    appUpdate = appUpdate,
    uiConfig = uiConfig,
    uiRelease = uiRelease,
    xmlTagRules = xmlTagRules,
    richMediaCacheQuotaMb = richMediaCacheQuotaMb,
    richMediaCacheUsedBytes = richMediaCacheUsedBytes,
    sessionCacheRetentionDays = sessionCacheRetentionDays,
    connMeta = connMeta.forTheme(),
)

internal fun AgentPocketUiState.toModalsHubSlice(): ModalsHubSlice = ModalsHubSlice(
    fridgeSheetOpen = fridgeSheetOpen,
    remoteOutline = remoteOutline,
    outlineLoading = outlineLoading,
    modelSettings = modelSettings,
    modelSettingsLoading = modelSettingsLoading,
    modelSettingsSaving = modelSettingsSaving,
    modelSettingsConflict = modelSettingsConflict,
    modelSettingsError = modelSettingsError,
    sessionTelemetry = sessionTelemetry,
    sessionTelemetryLoading = sessionTelemetryLoading,
    sessionTelemetryLoadingMore = sessionTelemetryLoadingMore,
    sessionTelemetryError = sessionTelemetryError,
    sessionTelemetryAgentScope = sessionTelemetryAgentScope,
    fridgeSubTab = fridgeSubTab,
    fridgeFilter = fridgeFilter,
    fridgeQuery = fridgeQuery,
    fridgeSyncing = fridgeSyncing,
    fridgeStatus = fridgeStatus,
    fridgeView = fridgeView,
    fridgeCapabilities = fridgeCapabilities,
    fridgeQueueCount = fridgeQueueCount,
    usageHeatmap = usageHeatmap,
    usageHeatmapLoading = usageHeatmapLoading,
    usageHeatmapError = usageHeatmapError,
    usageRecap = usageRecap,
    usageRecapPeriod = usageRecapPeriod,
    usageRecapLoading = usageRecapLoading,
    usageRecapError = usageRecapError,
    usageRecapUnsupported = usageRecapUnsupported,
    projectHub = projectHub,
    architecture = architecture,
    aiStudioConfig = aiStudioConfig,
    aiStudioConfigLoading = aiStudioConfigLoading,
    aiStudioConfigSaving = aiStudioConfigSaving,
)

internal fun directoryFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
    prev.perspective != next.perspective ||
        prev.lastHomePerspective != next.lastHomePerspective ||
        prev.platformFilter != next.platformFilter ||
        prev.availableWorkspaces != next.availableWorkspaces ||
        prev.creatingSession != next.creatingSession ||
        prev.pendingPins != next.pendingPins ||
        prev.archivingSessionIds != next.archivingSessionIds ||
        prev.statusLine != next.statusLine ||
        prev.rttMs != next.rttMs ||
        connectionProjectionChanged(prev.connMeta, next.connMeta) ||
        prev.sessions != next.sessions ||
        prev.hasMoreSessions != next.hasMoreSessions ||
        prev.loadingMoreSessions != next.loadingMoreSessions ||
        prev.totalSessionCount != next.totalSessionCount ||
        prev.sessionSearchQuery != next.sessionSearchQuery ||
        prev.sessionSearchRemoteResults != next.sessionSearchRemoteResults ||
        prev.sessionSearchLoading != next.sessionSearchLoading ||
        prev.selectableProjects != next.selectableProjects ||
        prev.projectEditingSupported != next.projectEditingSupported ||
        prev.projects != next.projects ||
        prev.sharedChanges != next.sharedChanges ||
        prev.platformSchedules != next.platformSchedules ||
        prev.draftSessionIds != next.draftSessionIds ||
        prev.serverTimelineSupported != next.serverTimelineSupported ||
        prev.directoryAccounts != next.directoryAccounts ||
        prev.savedHeroId != next.savedHeroId

internal fun chatStreamFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
    prev.activeSession !== next.activeSession ||
        activeSessionPinChanged(prev, next) ||
        prev.sessionBackStackDepth != next.sessionBackStackDepth ||
        prev.currentTurnId != next.currentTurnId ||
        prev.useMapMode != next.useMapMode ||
        prev.landscapeMap != next.landscapeMap ||
        prev.mapData !== next.mapData ||
        prev.browserViewport != next.browserViewport ||
        prev.chatStatus != next.chatStatus ||
        prev.chatStatusExtra != next.chatStatusExtra ||
        prev.streamCursorStatus != next.streamCursorStatus ||
        prev.streamCursorNotice != next.streamCursorNotice ||
        prev.hasOlderMessages != next.hasOlderMessages ||
        prev.loadingHistory != next.loadingHistory ||
        prev.loadingHistoryHint != next.loadingHistoryHint ||
        prev.chatMessageSearch != next.chatMessageSearch ||
        prev.justSentNonce != next.justSentNonce ||
        prev.chatOpenNonce != next.chatOpenNonce ||
        prev.turnWriteRevision != next.turnWriteRevision ||
        prev.chatLoadedNonce != next.chatLoadedNonce ||
        prev.nativeTurnWrites !== next.nativeTurnWrites ||
        prev.connMeta.online != next.connMeta.online ||
        prev.connMeta.stale != next.connMeta.stale

internal fun composerFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean {
    if (prev.activeDraft != next.activeDraft ||
        prev.handoffDrafts != next.handoffDrafts ||
        prev.steerConflict != next.steerConflict ||
        prev.liveSteerAvailable != next.liveSteerAvailable ||
        prev.liveSendModes != next.liveSendModes ||
        prev.slashHint != next.slashHint ||
        prev.pendingAttachments != next.pendingAttachments ||
        prev.pendingAttachmentsBySession != next.pendingAttachmentsBySession ||
        prev.sendingOperations != next.sendingOperations ||
        prev.queuedOperations != next.queuedOperations ||
        prev.busyQueuedOperations != next.busyQueuedOperations ||
        prev.activeSession !== next.activeSession ||
        prev.turnWriteRevision != next.turnWriteRevision ||
        prev.connMeta.online != next.connMeta.online ||
        prev.chatStatus != next.chatStatus ||
        prev.currentTurnId != next.currentTurnId
    ) {
        return true
    }
    if (prev.runProgress !== next.runProgress ||
        prev.liveTools !== next.liveTools ||
        prev.planSteps !== next.planSteps
    ) {
        val prevLive = hasActiveLiveRunProgress(prev.runProgress, prev.liveTools, prev.planSteps)
        val nextLive = hasActiveLiveRunProgress(next.runProgress, next.liveTools, next.planSteps)
        if (prevLive != nextLive) return true
        val prevRunning = isChatSessionRunning(prev.chatStatus, prev.activeSession?.status, prev.runProgress)
        val nextRunning = isChatSessionRunning(next.chatStatus, next.activeSession?.status, next.runProgress)
        if (prevRunning != nextRunning) return true
    }
    return false
}

internal fun runProgressFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
    prev.activeSession?.id != next.activeSession?.id ||
        prev.liveTools != next.liveTools ||
        prev.planSteps != next.planSteps ||
        prev.runProgress != next.runProgress ||
        prev.lastCompletedRunProgress != next.lastCompletedRunProgress ||
        prev.sessionGoal != next.sessionGoal ||
        prev.sessionCanClearGoal != next.sessionCanClearGoal ||
        prev.clearingSessionGoal != next.clearingSessionGoal ||
        prev.sessionPastGoals != next.sessionPastGoals ||
        prev.scheduledTasks != next.scheduledTasks ||
        prev.sessionContext != next.sessionContext ||
        prev.accountQuota != next.accountQuota ||
        prev.telemetryLabel != next.telemetryLabel ||
        prev.lastTelemetry !== next.lastTelemetry

internal fun chromeSettingsFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
    prev.nightMode != next.nightMode ||
        prev.activeSkinId != next.activeSkinId ||
        prev.paperJournal != next.paperJournal ||
        prev.themePalette != next.themePalette ||
        prev.streamPacePreset != next.streamPacePreset ||
        prev.edgeHandleLeft != next.edgeHandleLeft ||
        prev.mainTab != next.mainTab ||
        prev.useBubbleCanvas != next.useBubbleCanvas ||
        prev.fixtureScenario != next.fixtureScenario ||
        prev.demoTools != next.demoTools ||
        prev.offlineDemoMode != next.offlineDemoMode ||
        prev.toastMessage != next.toastMessage ||
        prev.releaseChannel != next.releaseChannel ||
        prev.devChannelNotice != next.devChannelNotice ||
        prev.appUpdate != next.appUpdate ||
        prev.uiConfig != next.uiConfig ||
        prev.uiRelease != next.uiRelease ||
        prev.xmlTagRules != next.xmlTagRules ||
        prev.richMediaCacheQuotaMb != next.richMediaCacheQuotaMb ||
        prev.richMediaCacheUsedBytes != next.richMediaCacheUsedBytes ||
        prev.sessionCacheRetentionDays != next.sessionCacheRetentionDays ||
        connectionProjectionChanged(prev.connMeta, next.connMeta)

internal fun modalsHubFieldsChanged(prev: AgentPocketUiState, next: AgentPocketUiState): Boolean =
    prev.fridgeSheetOpen != next.fridgeSheetOpen ||
        prev.remoteOutline != next.remoteOutline ||
        prev.outlineLoading != next.outlineLoading ||
        prev.modelSettings != next.modelSettings ||
        prev.modelSettingsLoading != next.modelSettingsLoading ||
        prev.modelSettingsSaving != next.modelSettingsSaving ||
        prev.modelSettingsConflict != next.modelSettingsConflict ||
        prev.modelSettingsError != next.modelSettingsError ||
        prev.sessionTelemetry != next.sessionTelemetry ||
        prev.sessionTelemetryLoading != next.sessionTelemetryLoading ||
        prev.sessionTelemetryLoadingMore != next.sessionTelemetryLoadingMore ||
        prev.sessionTelemetryError != next.sessionTelemetryError ||
        prev.sessionTelemetryAgentScope != next.sessionTelemetryAgentScope ||
        prev.fridgeSubTab != next.fridgeSubTab ||
        prev.fridgeFilter != next.fridgeFilter ||
        prev.fridgeQuery != next.fridgeQuery ||
        prev.fridgeSyncing != next.fridgeSyncing ||
        prev.fridgeStatus != next.fridgeStatus ||
        prev.fridgeView !== next.fridgeView ||
        prev.fridgeCapabilities !== next.fridgeCapabilities ||
        prev.fridgeQueueCount != next.fridgeQueueCount ||
        prev.usageHeatmap != next.usageHeatmap ||
        prev.usageHeatmapLoading != next.usageHeatmapLoading ||
        prev.usageHeatmapError != next.usageHeatmapError ||
        prev.usageRecap != next.usageRecap ||
        prev.usageRecapPeriod != next.usageRecapPeriod ||
        prev.usageRecapLoading != next.usageRecapLoading ||
        prev.usageRecapError != next.usageRecapError ||
        prev.usageRecapUnsupported != next.usageRecapUnsupported ||
        prev.projectHub != next.projectHub ||
        prev.architecture != next.architecture ||
        prev.aiStudioConfig != next.aiStudioConfig ||
        prev.aiStudioConfigLoading != next.aiStudioConfigLoading ||
        prev.aiStudioConfigSaving != next.aiStudioConfigSaving
