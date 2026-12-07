package com.lumi.agentpocket

import android.graphics.Bitmap
import android.net.Uri
import org.json.JSONObject
import java.util.UUID

data class PendingAttachmentItem(
    val localId: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val size: Long = 0,
    val isImage: Boolean = false,
    val sourceUri: Uri? = null,
    val cachedBytes: ByteArray? = null,
    val previewThumb: Bitmap? = null,
    val serverId: String = "",
    val serverObj: JSONObject? = null,
    val state: String = "uploading", // uploading | ready | error
    val uploadProgress: Int = 0,
    val error: String = ""
)

data class LiveToolActivity(
    val id: String,
    val name: String,
    val state: String,
    val summary: String = "",
    val durationMs: Long? = null,
    val detailSummary: String = "",
    val toolKind: String = "",
    val target: String = "",
    val exitCode: Int? = null,
    val detailAvailable: Boolean = false,
    val isSubagent: Boolean = false,
    val subagentRole: String? = null,
    val subagentLink: SubagentLink? = null,
    val activityOrdinal: Int? = null
)

data class AgentPocketUiState(
    val nightMode: Boolean = false,
    val activeSkinId: String = "liquid_glass",
    val paperJournal: Boolean = false,
    val themePalette: String = "mint",    // mint | sky | cream
    val streamPacePreset: StreamingRenderPacer.PacePreset = StreamingRenderPacer.PacePreset.BALANCED,
    val edgeHandleLeft: Boolean = false,
    val mainTab: String = "agents",       // agents | fridge (kept for legacy compatibility)
    val fridgeSheetOpen: Boolean = false,
    val perspective: String = "platform", // project | platform | fridge
    val lastHomePerspective: String = "platform",
    val platformFilter: String = "all",   // all | codex | antigravity | lumi | aistudio
    val availableWorkspaces: List<String> = emptyList(),
    val creatingSession: Boolean = false,
    val activePinRow: PocketModels.SessionItem? = null,
    val pendingPins: Map<String, PocketModels.SessionItem> = emptyMap(),
    val archivingSessionIds: Set<String> = emptySet(),
    val useBubbleCanvas: Boolean = true,
    val fixtureScenario: WorkbenchModels.FixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
    val demoTools: Boolean = false,
    val offlineDemoMode: Boolean = false,
    val statusLine: String = "正在连接电脑中枢…",
    val rttMs: Long = -1L,
    val connMeta: PocketModels.ConnectionMeta = PocketModels.ConnectionMeta(),
    val sessions: List<PocketModels.SessionItem> = emptyList(),
    val hasMoreSessions: Boolean = false,
    val loadingMoreSessions: Boolean = false,
    val totalSessionCount: Int = 0,
    val sessionSearchQuery: String = "",
    val sessionSearchRemoteResults: List<PocketModels.SessionItem> = emptyList(),
    val sessionSearchLoading: Boolean = false,
    val selectableProjects: Set<String> = emptySet(),
    val projectEditingSupported: Boolean = false,
    val projects: List<TimelineModel.ProjectGroup> = emptyList(),
    val sharedChanges: List<WorkbenchModels.SharedChangeItem> = emptyList(),
    val platformSchedules: List<WorkbenchModels.PlatformScheduleItem> = emptyList(),
    val draftSessionIds: Set<String> = emptySet(),
    val serverTimelineSupported: Boolean = false,

    // Active Chat / 2D Archipelago Map state
    val activeSession: PocketModels.SessionItem? = null,
    val sessionBackStackDepth: Int = 0,
    val currentTurnId: String = "",
    val liveSteerAvailable: Boolean = false,
    val liveSendModes: WorkbenchModels.SendModesSnapshot? = null,
    val activeDraft: WorkbenchModels.SessionDraft = WorkbenchModels.SessionDraft(""),
    val handoffDrafts: Map<String, PendingHandoffDraft> = emptyMap(),
    val steerConflict: String? = null,
    val useMapMode: Boolean = false,
    val landscapeMap: Boolean = false,
    val mapData: PocketModels.ConversationMapData = PocketModels.ConversationMapData(),
    val remoteOutline: List<SessionCapabilities.OutlineAnchor>? = null,
    val outlineLoading: Boolean = false,
    val modelSettings: SessionCapabilities.ModelSettingsState? = null,
    val modelSettingsLoading: Boolean = false,
    val modelSettingsSaving: Boolean = false,
    val modelSettingsConflict: String? = null,
    val modelSettingsError: String? = null,
    val accountQuota: WorkbenchModels.AccountQuotaOverview? = null,
    val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview> = emptyMap(),
    val sessionContext: WorkbenchModels.SessionContextSnapshot? = null,
    val sessionTelemetry: SessionTelemetryModels.SessionTelemetrySnapshot? = null,
    val sessionTelemetryLoading: Boolean = false,
    val sessionTelemetryLoadingMore: Boolean = false,
    val sessionTelemetryError: String? = null,
    val sessionTelemetryAgentScope: String = "all",
    val slashHint: SlashCatalogHint? = null,
    val scheduledTasks: SessionScheduledTasks? = null,
    val browserViewport: BrowserViewport? = null,
    val chatStatus: String = "idle",
    val chatStatusExtra: String = "",
    val streamCursorStatus: String = "",
    val streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE,
    val liveTools: List<LiveToolActivity> = emptyList(),
    val planSteps: List<WorkbenchModels.PlanStepItem> = emptyList(),
    val runProgress: RunProgressModels.RunProgressSnapshot? = null,
    val lastCompletedRunProgress: RunProgressModels.RunProgressSnapshot? = null,
    val sessionGoal: RunProgressModels.RunGoal? = null,
    val sessionCanClearGoal: Boolean = false,
    val clearingSessionGoal: Boolean = false,
    val sessionPastGoals: List<RunProgressModels.RunGoal> = emptyList(),
    val telemetryLabel: String = "⚡",
    val lastTelemetry: JSONObject? = null,
    val pendingAttachments: List<PendingAttachmentItem> = emptyList(),
    val pendingAttachmentsBySession: Map<String, List<PendingAttachmentItem>> = emptyMap(),
    val hasOlderMessages: Boolean = false,
    val loadingHistory: Boolean = false,
    val loadingHistoryHint: String = "",
    val chatMessageSearch: ChatRemoteSearchState = ChatRemoteSearchState(),
    val sendingOperations: Map<String, String> = emptyMap(),
    val justSentNonce: Long = 0L,
    val chatOpenNonce: Long = 0L,
    val turnWriteRevision: Long = 0L,
    val chatLoadedNonce: Long = 0L,
    val savedHeroId: String = "",
    val toastMessage: String? = null,

    // FridgeLedger state
    val fridgeSubTab: String = "items",
    val fridgeFilter: String = "",
    val fridgeQuery: String = "",
    val fridgeSyncing: Boolean = false,
    val fridgeStatus: String = "读取本机缓存",
    val fridgeView: JSONObject = JSONObject(),
    val fridgeCapabilities: JSONObject? = null,
    val fridgeQueueCount: Int = 0,

    // In-App Signed APK Self-Update state (/api/app/updates/current)
    val releaseChannel: ReleaseChannel = ReleaseChannel.REL,
    val devChannelNotice: String = "",
    val appUpdate: AppUpdater.AppUpdateUiState = AppUpdater.AppUpdateUiState(),
    // Hot-Reload Signed UI Config (/api/app/ui-config & SSE uiConfig)
    val uiConfig: UiRemoteConfig = UiRemoteConfig(),
    // Versioned UI release management & offline rollback state (ISS-167)
    val uiRelease: UiReleaseUiState = UiReleaseUiState(),
    // 28-Day Natural-Day Usage Heatmap (/api/timeline?view=usage-heatmap&days=28)
    val usageHeatmap: UsageHeatmapSnapshot? = null,
    val usageHeatmapLoading: Boolean = false,
    val usageHeatmapError: String? = null,
    // Daily / Weekly / Monthly Fun Usage Recap (/api/timeline?view=usage-recap)
    val usageRecap: UsageRecapSnapshot? = null,
    val usageRecapPeriod: String = "day",
    val usageRecapLoading: Boolean = false,
    val usageRecapError: String? = null,
    val usageRecapUnsupported: Boolean = false,
    // APM Project Hub (Separated Issues, Ideas, Batch Train & Swarm)
    val projectHub: BacklogModels.ProjectHubState = BacklogModels.ProjectHubState(),
    // Developer-gated Project Architecture SSOT View (ISS-029 Phase 2)
    val architecture: ArchitectureModels.UiState = ArchitectureModels.UiState(),
    // AI Studio live Run Settings & System Instructions + SillyTavern XML Tag Rules (IDEA-009 / IDEA-010)
    val aiStudioConfig: AiStudioConfigState? = null,
    val aiStudioConfigLoading: Boolean = false,
    val aiStudioConfigSaving: Boolean = false,
    val xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    // Dedicated composer-docked queued/waiting operations tray (ISS-037 / ISS-091)
    val queuedOperations: List<QueuedOperationItem> = emptyList(),
    val busyQueuedOperations: Map<String, String> = emptyMap(),
    // Rich media private disk LRU cache quota (150 / 192 / 256 MiB) & live usage (IDEA-020 / ISS-159)
    val richMediaCacheQuotaMb: Int = RichMediaCacheQuota.DEFAULT.mb,
    val richMediaCacheUsedBytes: Long = 0L,
    // Mobile local session cache unused-age retention days (ISS-272 / P-1NG): 7 / 14 (default) / 30 / 0 (unlimited)
    val sessionCacheRetentionDays: Int = SessionCacheRetention.DEFAULT.days,
    internal val nativeTurnWrites: NativeTurnWritePublication? = null,
) {
    /** Whether the currently active session has an in-flight submission. */
    val sending: Boolean
        get() = isSending(activeSession?.id)

    fun isSending(sessionId: String?): Boolean =
        !sessionId.isNullOrBlank() && sessionId in sendingOperations

    fun pendingAttachmentsFor(sessionId: String?): List<PendingAttachmentItem> {
        if (sessionId.isNullOrBlank()) return emptyList()
        return if (activeSession?.id == sessionId) {
            pendingAttachments
        } else {
            pendingAttachmentsBySession[sessionId].orEmpty()
        }
    }
}

/**
 * Pure canonical merger for independent session-level [RunProgressModels.RunGoal] state:
 * - On session switch ([sessionChanged] == true), resets to [incoming].
 * - Within the same session:
 *   - Explicit clear ([hasGoalField] == true && [incoming] == null) -> `null`.
 *   - Incoming goal ([incoming] != null) -> updates (preventing a non-long-goal turn task from clobbering a long goal).
 *   - Omitted goal field ([hasGoalField] == false) -> preserves [current] across idle / follow-up / /compact transitions.
 */
internal fun mergeSessionGoal(
    current: RunProgressModels.RunGoal?,
    incoming: RunProgressModels.RunGoal?,
    hasGoalField: Boolean,
    sessionChanged: Boolean,
    incomingPastGoals: List<RunProgressModels.RunGoal> = emptyList()
): RunProgressModels.RunGoal? {
    if (sessionChanged) return incoming
    if (!hasGoalField) {
        if (current != null &&
            incomingPastGoals.any { isServerGoalTerminal(it) && RunProgressModels.isSameGoalRecord(it, current) }
        ) {
            return null
        }
        return current
    }
    if (incoming == null) return null
    if (current != null && current.isLongGoal && !incoming.isLongGoal) return current
    return incoming
}

internal fun mergeSessionPastGoals(
    current: List<RunProgressModels.RunGoal>,
    incoming: List<RunProgressModels.RunGoal>,
    hasPastGoalsField: Boolean,
    previousGoal: RunProgressModels.RunGoal?,
    nextGoal: RunProgressModels.RunGoal?,
    sessionChanged: Boolean
): List<RunProgressModels.RunGoal> {
    val base = when {
        sessionChanged -> incoming
        hasPastGoalsField -> incoming + current
        else -> current
    }
    val archived = buildList {
        // Fallback for older gateways: retain locally observed completed long goals when released or superseded.
        if (!sessionChanged && previousGoal != null && isServerGoalTerminal(previousGoal) &&
            !RunProgressModels.isSameGoalRecord(previousGoal, nextGoal)
        ) {
            add(
                previousGoal.copy(
                    status = "completed",
                    mode = previousGoal.mode.ifBlank { "long_goal" },
                    completedAt = previousGoal.completedAt.ifBlank { previousGoal.updatedAt }
                )
            )
        }
        addAll(base)
    }
    val filtered = if (nextGoal != null) {
        archived.filterNot { RunProgressModels.isSameGoalRecord(it, nextGoal) }
    } else {
        archived
    }
    return RunProgressModels.dedupePastGoals(filtered, limit = 5)
}

internal fun resolveIncomingSessionPastGoalsField(
    snapshotObj: JSONObject?,
    progressObj: JSONObject?,
    refreshed: PocketModels.SessionItem?
): RunProgressModels.ParsedPastGoalsField {
    val prog = RunProgressModels.parsePastGoalsFieldJson(progressObj)
    val sess = when {
        snapshotObj != null && snapshotObj.has("pastGoals") -> RunProgressModels.parsePastGoalsFieldJson(snapshotObj)
        refreshed != null && refreshed.hasPastGoalsField -> RunProgressModels.parseSessionPastGoalsField(refreshed)
        else -> RunProgressModels.ParsedPastGoalsField(present = false, pastGoals = emptyList())
    }
    return when {
        prog.present && prog.pastGoals.isNotEmpty() -> prog
        sess.present && sess.pastGoals.isNotEmpty() -> sess
        sess.present -> sess
        prog.present -> prog
        else -> RunProgressModels.ParsedPastGoalsField(present = false, pastGoals = emptyList())
    }
}

internal fun resolveIncomingSessionGoalField(
    snapshotObj: JSONObject?,
    progressObj: JSONObject?,
    refreshed: PocketModels.SessionItem?
): RunProgressModels.ParsedGoalField {
    val rawProg = RunProgressModels.parseGoalFieldJson(progressObj)
    val prog = if (rawProg.present && rawProg.goal != null && !rawProg.goal.isLongGoal) {
        RunProgressModels.ParsedGoalField(present = false, goal = null)
    } else {
        rawProg
    }
    val rawSess = when {
        snapshotObj != null && snapshotObj.has("goal") -> RunProgressModels.parseGoalFieldJson(snapshotObj)
        refreshed != null && refreshed.hasGoalField -> RunProgressModels.parseSessionGoalField(refreshed)
        else -> RunProgressModels.ParsedGoalField(present = false, goal = null)
    }
    val sess = if (rawSess.present && rawSess.goal != null && !rawSess.goal.isLongGoal) {
        RunProgressModels.ParsedGoalField(present = false, goal = null)
    } else {
        rawSess
    }
    return when {
        prog.present && prog.goal != null -> prog
        sess.present && sess.goal != null -> sess
        sess.present -> sess
        prog.present -> prog
        else -> RunProgressModels.ParsedGoalField(present = false, goal = null)
    }
}
