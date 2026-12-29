package com.lumi.agentpocket

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.lumi.agentpocket.R

internal enum class HubPage(val tabIndex: Int, @StringRes val labelRes: Int) {
    Overview(0, R.string.hub_page_overview),
    Issues(1, R.string.hub_page_issues),
    Ideas(2, R.string.hub_page_ideas),
    Swarm(3, R.string.hub_page_swarm),
    Collab(4, R.string.hub_page_collab);

    companion object {
        fun fromTabIndex(index: Int): HubPage = when (index.coerceIn(0, 4)) {
            1 -> Issues
            2 -> Ideas
            3 -> Swarm
            4 -> Collab
            else -> Overview
        }
    }
}

internal enum class HubNavDirection {
    Forward,
    Backward,
    Reset
}

internal data class HubVisitSnapshot(
    val navStack: HubBackStack,
    val issueFilter: String = "active",
    val ideaFilter: String = "active",
    val openedIdeas: List<String> = emptyList(),
    val selectedProject: String? = null,
    val collabFilter: String = "waiting",
)

/**
 * Pure JVM-testable session store for [ProjectHubKeepAliveOverlay] (P-1OE):
 * Keeps the composed Hub tree alive across open/close cycles while preserving per-`hubKey`
 * drill-down & filter state across handoff-undo jumps and resetting cleanly on fresh opens.
 */
internal class ProjectHubKeepAliveSessionStore(
    private val maxEntries: Int = 8
) {
    private val snapshots = LinkedHashMap<String, HubVisitSnapshot>()

    fun resolveOnOpen(hubKey: String, initialTab: Int): HubVisitSnapshot {
        if (hubKey.isNotBlank()) {
            snapshots[hubKey]?.let { return it }
        }
        return HubVisitSnapshot(
            navStack = HubBackStack.initial(initialTab),
            issueFilter = "active",
            ideaFilter = "active",
            openedIdeas = emptyList()
        )
    }

    fun record(hubKey: String, snapshot: HubVisitSnapshot) {
        if (hubKey.isBlank()) return
        snapshots.remove(hubKey)
        snapshots[hubKey] = snapshot
        while (snapshots.size > maxEntries) {
            val eldestKey = snapshots.entries.firstOrNull()?.key ?: break
            snapshots.remove(eldestKey)
        }
    }

    fun retainOnly(activeKeys: Set<String>) {
        val it = snapshots.keys.iterator()
        while (it.hasNext()) {
            if (it.next() !in activeKeys) it.remove()
        }
    }

    fun snapshotFor(hubKey: String): HubVisitSnapshot? = snapshots[hubKey]
}

internal data class HubOverlayVisit(
    val visible: Boolean,
    val openNonce: Int,
    val hubKey: String,
    val retainedVisits: Set<String>,
    val initialTab: Int,
    val initialProject: String?,
)

internal data class HubSheetState(
    val projectHub: BacklogModels.ProjectHubState,
    val activeSession: PocketModels.SessionItem?,
    val sessions: List<PocketModels.SessionItem>,
    val nightMode: Boolean,
    val themePalette: String,
    val rawProjectHub: BacklogModels.ProjectHubState = projectHub,
    val projects: List<TimelineModel.ProjectGroup> = emptyList(),
)

@Composable
internal fun rememberHubSheetState(state: AgentPocketUiState, hub: BacklogModels.ProjectHubState) =
    remember(hub, state.projectHub, state.projects, state.activeSession, state.sessions, state.nightMode, state.themePalette) {
        HubSheetState(
            projectHub = hub,
            activeSession = state.activeSession,
            sessions = state.sessions,
            nightMode = state.nightMode,
            themePalette = state.themePalette,
            rawProjectHub = state.projectHub,
            projects = state.projects,
        )
    }

internal data class HubSheetActions(
    val onRefresh: () -> Unit,
    val onAutoRefresh: (() -> Unit)?,
    val onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    val onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    val onClearIssueDraft: () -> Unit,
    val onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    val onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    val onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit,
    val onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit,
    val onDiscussIssue: (BacklogModels.IssueItem) -> Unit,
    val onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    val onClearIdeaDraft: () -> Unit,
    val onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit,
    val onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    val onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    val onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit,
    val onDiscussIdea: (BacklogModels.IdeaItem) -> Unit,
    val onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    val onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    val onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    val onJumpToSession: (String) -> Unit,
    val onJumpToAnchor: (CollabJumpTarget) -> Unit = { onJumpToSession(it.sessionId) },
    val onLoadCollabDetail: (String, (CollabTopicDetail?, String?) -> Unit) -> Unit = { _, cb -> cb(null, null) },
    val onResolveCollabConflict: (String, String, String, List<String>, String?, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, _, cb -> cb(false) },
    val onAcceptCollabHandoff: (String, String, Int, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    val onRejectCollabHandoff: (String, String, Int, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, cb -> cb(false) },
    val onSetCollabDecision: (String, String, String, String?, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    val onWithdrawCollabDecision: (String, String, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    val onPostCollabNote: (String, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    val onDismiss: () -> Unit,
)

internal data class PendingHaltRequest(
    val mission: BacklogModels.MissionItem,
    val member: BacklogModels.MissionMemberItem
)

internal sealed interface PendingCoordinatorHandoff {
    val projectId: String
    val itemLabel: String

    data class Issue(val issue: BacklogModels.IssueItem) : PendingCoordinatorHandoff {
        override val projectId: String get() = issue.project
        override val itemLabel: String get() = issue.displayKey()
    }

    data class Idea(val idea: BacklogModels.IdeaItem) : PendingCoordinatorHandoff {
        override val projectId: String get() = idea.project
        override val itemLabel: String get() = idea.id
    }
}

@Stable
internal class HubModalState(
    initialBindings: Map<String, ProjectCoordinatorBinding>,
    roleProject: androidx.compose.runtime.MutableState<String?> = mutableStateOf(null),
) {
    var showCreateMenu by mutableStateOf(false)
    var showCreateIssue by mutableStateOf(false)
    var showCreateIdea by mutableStateOf(false)
    var editingIssue by mutableStateOf<BacklogModels.IssueItem?>(null)
    var editingIdea by mutableStateOf<BacklogModels.IdeaItem?>(null)
    var pendingSettle by mutableStateOf<PendingSettleRequest?>(null)
    var pendingHalt by mutableStateOf<PendingHaltRequest?>(null)
    var inspectingMissionId by mutableStateOf<String?>(null)
    var inspectingCollabTopicId by mutableStateOf<String?>(null)
    var previewAttachment by mutableStateOf<SharedAttachment?>(null)
    var coordinatorBindings by mutableStateOf(initialBindings)
    var coordinatorPickerProject by mutableStateOf<String?>(null)
    var localRoleProject by roleProject
    var apmRoleDirectory by mutableStateOf<Pair<String, ApmRoleDirectory>?>(null)
    var pendingHandoff by mutableStateOf<PendingCoordinatorHandoff?>(null)
}

internal class HubHostSession(
    val navStack: HubBackStack,
    val issueFilter: String,
    val ideaFilter: String,
    val collabFilter: String,
    val openedIdeas: List<String>,
    val selectedProject: String?,
    val selectedProjectLabel: String?,
    val projectOptions: List<HubProjectScopeOption>,
    val totalOpenIssues: Int,
    val overviewProjectId: String,
    val overviewCoordinator: ResolvedProjectCoordinator?,
    val overviewCoordinatorRunning: Boolean,
    val modals: HubModalState,
    val onSelectProject: (String?) -> Unit,
    val onRecordProjectOperation: (String) -> Unit,
    val onIssueFilterChange: (String) -> Unit,
    val onIdeaFilterChange: (String) -> Unit,
    val onCollabFilterChange: (String) -> Unit,
    val onOpenedIdeasChange: (List<String>) -> Unit,
    val onPushPage: (HubPage) -> Unit,
    val onHeaderBackClick: () -> Unit,
    val onSystemBackPress: () -> Unit,
    val requestIssueHandoff: (BacklogModels.IssueItem) -> Unit,
    val requestIdeaHandoff: (BacklogModels.IdeaItem) -> Unit,
    val requestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    val requestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
    val jumpToSession: (String) -> Unit,
    val jumpToAnchor: (CollabJumpTarget) -> Unit,
) {
    val currentPage: HubPage get() = navStack.current
    val canInterceptBack: Boolean get() = navStack.canPop
}

@Composable
internal fun rememberHubHostSession(
    inWindowKeepAlive: Boolean,
    visible: Boolean,
    openNonce: Int,
    hubKey: String,
    retainedVisits: Set<String>,
    visitStore: ProjectHubKeepAliveSessionStore,
    state: HubSheetState,
    store: PocketStore,
    initialTab: Int,
    initialProject: String?,
    selectedProject: String?,
    projectOptions: List<HubProjectScopeOption>,
    totalOpenIssues: Int,
    onSelectProject: (String?) -> Unit,
    onRecordProjectOperation: (String) -> Unit,
    actions: HubSheetActions,
): HubHostSession {
    val hub = state.projectHub
    val initialSnapshot = remember(inWindowKeepAlive, hubKey, initialTab) {
        if (inWindowKeepAlive) visitStore.resolveOnOpen(hubKey, initialTab)
        else HubVisitSnapshot(navStack = HubBackStack.initial(initialTab))
    }
    var navStack by rememberSaveable(stateSaver = HubBackStack.Saver) { mutableStateOf(initialSnapshot.navStack) }
    var issueFilter by rememberSaveable { mutableStateOf(initialSnapshot.issueFilter) }
    var ideaFilter by rememberSaveable { mutableStateOf(initialSnapshot.ideaFilter) }
    var collabFilter by rememberSaveable { mutableStateOf(initialSnapshot.collabFilter) }
    var openedIdeas by rememberSaveable { mutableStateOf(initialSnapshot.openedIdeas) }
    val roleProject = rememberSaveable(store.hostId, hubKey) { mutableStateOf<String?>(null) }
    val modals = remember(store, hubKey) { HubModalState(ProjectCoordinatorStore.readAll(store), roleProject) }

    if (inWindowKeepAlive) {
        LaunchedEffect(visible, openNonce, hubKey, initialTab) {
            if (visible) {
                val restored = visitStore.resolveOnOpen(hubKey, initialTab)
                navStack = restored.navStack
                issueFilter = restored.issueFilter
                ideaFilter = restored.ideaFilter
                collabFilter = restored.collabFilter
                openedIdeas = restored.openedIdeas
                modals.showCreateMenu = false
                modals.coordinatorBindings = ProjectCoordinatorStore.readAll(store)
            } else {
                modals.showCreateMenu = false
            }
        }
        LaunchedEffect(visible, hubKey, navStack, issueFilter, ideaFilter, collabFilter, openedIdeas, selectedProject) {
            if (visible && hubKey.isNotBlank()) {
                visitStore.record(
                    hubKey,
                    HubVisitSnapshot(navStack, issueFilter, ideaFilter, openedIdeas, selectedProject, collabFilter)
                )
            }
        }
        LaunchedEffect(retainedVisits) { visitStore.retainOnly(retainedVisits) }
    }

    val currentPage = navStack.current
    LaunchedEffect(currentPage) { modals.showCreateMenu = false }

    val selectedProjectLabel = remember(selectedProject, projectOptions) {
        selectedProject?.let { key ->
            projectOptions.firstOrNull { it.key == key }?.label
                ?: ProjectCoordinatorStore.projectDisplayName(key)
        }
    }
    val overviewProjectId = remember(selectedProject, initialProject, state.activeSession, hub.issues, hub.ideas, hub.issueDraft.project, hub.coordinators) {
        (selectedProject ?: initialProject)?.takeIf { it.isNotBlank() }?.let(hub.coordinators::canonicalKey)
            ?: ProjectCoordinatorStore.resolveOverviewProjectId(
                activeSession = state.activeSession,
                issues = hub.issues,
                ideas = hub.ideas,
                draftProject = hub.issueDraft.project
            )
    }
    val overviewCoordinator = remember(overviewProjectId, modals.coordinatorBindings, state.sessions, hub.coordinators) {
        ProjectCoordinatorStore.resolveCoordinator(
            projectId = overviewProjectId,
            bindings = modals.coordinatorBindings,
            sessions = state.sessions,
            registry = hub.coordinators
        )
    }
    val activeDirectory = hub.coordinators.directoryFor(overviewProjectId)
    LaunchedEffect(overviewProjectId, activeDirectory, modals) {
        val (key, opened) = modals.apmRoleDirectory ?: return@LaunchedEffect
        if (key != overviewProjectId || activeDirectory == null ||
            opened.project != activeDirectory.project || opened.gatewayId != activeDirectory.gatewayId
        ) {
            modals.apmRoleDirectory = null
        }
    }
    val overviewCoordinatorRunning = remember(overviewCoordinator, state.sessions) {
        val sid = overviewCoordinator?.sessionId ?: return@remember false
        val statusLower = state.sessions.firstOrNull { it.id == sid }?.status?.trim()?.lowercase().orEmpty()
        statusLower in setOf("running", "streaming", "working")
    }

    val requestIssueHandoff: (BacklogModels.IssueItem) -> Unit = { issue ->
        val resolved = ProjectCoordinatorStore.resolveCoordinator(
            projectId = issue.project,
            bindings = modals.coordinatorBindings,
            sessions = state.sessions,
            fallbackCoordinatorSessionId = issue.coordinatorSessionId,
            fallbackCoordinatorLabel = issue.coordinatorLabel,
            registry = hub.coordinators
        )
        if (resolved != null) {
            actions.onDiscussIssue(issue.copy(handoffSessionId = resolved.sessionId))
        } else {
            modals.pendingHandoff = PendingCoordinatorHandoff.Issue(issue)
            modals.coordinatorPickerProject = ProjectCoordinatorStore.normalizeProjectKey(issue.project)
        }
    }
    val requestIdeaHandoff: (BacklogModels.IdeaItem) -> Unit = { idea ->
        val resolved = ProjectCoordinatorStore.resolveCoordinator(
            projectId = idea.project,
            bindings = modals.coordinatorBindings,
            sessions = state.sessions,
            registry = hub.coordinators
        )
        if (resolved != null) {
            actions.onDiscussIdea(idea.copy(handoffSessionId = resolved.sessionId))
        } else {
            modals.pendingHandoff = PendingCoordinatorHandoff.Idea(idea)
            modals.coordinatorPickerProject = ProjectCoordinatorStore.normalizeProjectKey(idea.project)
        }
    }
    val requestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit = { mission, memberIds ->
        if (mission.hasCodeWorkerToSettle(memberIds)) {
            modals.pendingSettle = PendingSettleRequest(mission, memberIds)
        } else {
            actions.onSettleMission(mission.missionId, memberIds, false)
        }
    }
    val requestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit = { mission, member ->
        modals.pendingHalt = PendingHaltRequest(mission, member)
    }
    val jumpToSession: (String) -> Unit = { sid ->
        actions.onDismiss()
        actions.onJumpToSession(sid)
    }
    val jumpToAnchor: (CollabJumpTarget) -> Unit = { target ->
        actions.onDismiss()
        actions.onJumpToAnchor(target)
    }

    return HubHostSession(
        navStack = navStack,
        issueFilter = issueFilter,
        ideaFilter = ideaFilter,
        collabFilter = collabFilter,
        openedIdeas = openedIdeas,
        selectedProject = selectedProject,
        selectedProjectLabel = selectedProjectLabel,
        projectOptions = projectOptions,
        totalOpenIssues = totalOpenIssues,
        overviewProjectId = overviewProjectId,
        overviewCoordinator = overviewCoordinator,
        overviewCoordinatorRunning = overviewCoordinatorRunning,
        modals = modals,
        onSelectProject = onSelectProject,
        onRecordProjectOperation = onRecordProjectOperation,
        onIssueFilterChange = { issueFilter = it },
        onIdeaFilterChange = { ideaFilter = it },
        onCollabFilterChange = { collabFilter = it },
        onOpenedIdeasChange = { openedIdeas = it },
        onPushPage = { navStack = navStack.push(it) },
        onHeaderBackClick = { navStack = navStack.goToOverview() },
        onSystemBackPress = { navStack = navStack.popOrDismiss().first },
        requestIssueHandoff = requestIssueHandoff,
        requestIdeaHandoff = requestIdeaHandoff,
        requestSettle = requestSettle,
        requestHalt = requestHalt,
        jumpToSession = jumpToSession,
        jumpToAnchor = jumpToAnchor,
    )
}
