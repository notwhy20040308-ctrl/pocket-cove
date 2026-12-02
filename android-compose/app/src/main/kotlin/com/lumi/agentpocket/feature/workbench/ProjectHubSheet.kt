package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal enum class HubPage(val tabIndex: Int, @StringRes val labelRes: Int) {
    Overview(0, R.string.hub_page_overview),
    Issues(1, R.string.hub_page_issues),
    Ideas(2, R.string.hub_page_ideas),
    Swarm(3, R.string.hub_page_swarm);

    companion object {
        fun fromTabIndex(index: Int): HubPage = when (index.coerceIn(0, 3)) {
            1 -> Issues
            2 -> Ideas
            3 -> Swarm
            else -> Overview
        }
    }
}

internal enum class HubNavDirection {
    Forward,
    Backward,
    Reset
}

/**
 * Pure two-layer navigation stack for Project Hub:
 * - Opening from `initialTab == 0` starts at `[Overview]`.
 * - Opening directly from a Home domain tile (`1`/`2`/`3`) starts at `[Subpage]`, so system back
 *   exits symmetrically to Home while top-left `‹ 总览` lets the user jump to `[Overview]` anytime.
 * - Drilling down from `Overview` pushes `[Overview, Subpage]`, so system edge-swipe back pops
 *   smoothly to `[Overview]` instead of dismissing the entire sheet.
 */
internal data class HubBackStack(
    val entries: List<HubPage> = listOf(HubPage.Overview),
    val lastDirection: HubNavDirection = HubNavDirection.Reset
) {
    init {
        require(entries.isNotEmpty()) { "HubBackStack must contain at least one page" }
    }

    val current: HubPage get() = entries.last()
    val isOverview: Boolean get() = current == HubPage.Overview
    val canPop: Boolean get() = entries.size > 1
    val depth: Int get() = entries.size

    fun push(target: HubPage): HubBackStack {
        if (target == current) return this
        if (target == HubPage.Overview) return goToOverview()
        val nextEntries = if (entries.first() == HubPage.Overview) {
            listOf(HubPage.Overview, target)
        } else {
            entries.filterNot { it == target } + target
        }
        return HubBackStack(entries = nextEntries, lastDirection = HubNavDirection.Forward)
    }

    fun goToOverview(): HubBackStack {
        if (entries == listOf(HubPage.Overview)) return this
        return HubBackStack(entries = listOf(HubPage.Overview), lastDirection = HubNavDirection.Backward)
    }

    fun popOrDismiss(): Pair<HubBackStack, Boolean> {
        if (!canPop) return this to false
        return HubBackStack(entries = entries.dropLast(1), lastDirection = HubNavDirection.Backward) to true
    }

    companion object {
        fun initial(initialTab: Int): HubBackStack =
            HubBackStack(
                entries = listOf(HubPage.fromTabIndex(initialTab)),
                lastDirection = HubNavDirection.Reset
            )

        val Saver: Saver<HubBackStack, List<Int>> = Saver(
            save = { stack ->
                buildList {
                    add(stack.lastDirection.ordinal)
                    stack.entries.forEach { add(it.tabIndex) }
                }
            },
            restore = { saved ->
                if (saved.size < 2) {
                    HubBackStack()
                } else {
                    val dir = HubNavDirection.entries.getOrElse(saved.first()) { HubNavDirection.Reset }
                    val pages = saved.drop(1).map { HubPage.fromTabIndex(it) }.ifEmpty { listOf(HubPage.Overview) }
                    HubBackStack(entries = pages, lastDirection = dir)
                }
            }
        )
    }
}

internal data class HubVisitSnapshot(
    val navStack: HubBackStack,
    val issueFilter: String = "active",
    val ideaFilter: String = "active",
    val openedIdeas: List<String> = emptyList()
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

private data class PendingHaltRequest(
    val mission: BacklogModels.MissionItem,
    val member: BacklogModels.MissionMemberItem
)

private sealed interface PendingCoordinatorHandoff {
    val projectId: String
    val itemLabel: String

    data class Issue(val issue: BacklogModels.IssueItem) : PendingCoordinatorHandoff {
        override val projectId: String get() = issue.project
        override val itemLabel: String get() = issue.id
    }

    data class Idea(val idea: BacklogModels.IdeaItem) : PendingCoordinatorHandoff {
        override val projectId: String get() = idea.project
        override val itemLabel: String get() = idea.id
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectHubKeepAliveOverlay(
    visible: Boolean,
    openNonce: Int,
    hubKey: String,
    retainedVisits: Set<String>,
    stateFlow: StateFlow<AgentPocketUiState>,
    store: PocketStore,
    initialTab: Int = 0,
    initialProject: String? = null,
    onRefresh: () -> Unit,
    onAutoRefresh: () -> Unit = onRefresh,
    onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearIssueDraft: () -> Unit,
    onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit = { _, _ -> },
    onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit = { _, _, _, _, _, _, _ -> },
    onDiscussIssue: (BacklogModels.IssueItem) -> Unit = {},
    onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearIdeaDraft: () -> Unit,
    onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit = {},
    onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit = { id, _, _, _, st -> onUpdateIdeaStatus(id, st) },
    onDiscussIdea: (BacklogModels.IdeaItem) -> Unit = {},
    onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    onJumpToSession: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Keep navigation stack, SaveableStateHolder scroll anchors, and visit store alive across
    // open/close cycles while ceasing composition & state collection completely once exit finishes.
    val pages = rememberSaveableStateHolder()
    val visitStore = remember { ProjectHubKeepAliveSessionStore() }
    LaunchedEffect(retainedVisits) {
        visitStore.retainOnly(retainedVisits)
    }

    var keepMountedDuringExit by remember { mutableStateOf(visible) }
    if (visible && !keepMountedDuringExit) {
        keepMountedDuringExit = true
    }
    if (!visible && !keepMountedDuringExit) {
        return
    }

    val rawState by stateFlow.collectAsState()
    val filteredHub = remember(rawState.projectHub, initialProject) {
        if (initialProject.isNullOrBlank()) rawState.projectHub
        else rawState.forHubDrawerProject(initialProject).projectHub
    }
    val hubState = if (filteredHub === rawState.projectHub) rawState else rawState.copy(projectHub = filteredHub)

    ProjectHubHost(
        inWindowKeepAlive = true,
        visible = visible,
        openNonce = openNonce,
        hubKey = hubKey,
        retainedVisits = retainedVisits,
        externalPages = pages,
        externalVisitStore = visitStore,
        onKeepAliveExitFinished = {
            if (!visible) keepMountedDuringExit = false
        },
        state = hubState,
        store = store,
        initialTab = initialTab,
        initialProject = initialProject,
        onRefresh = onRefresh,
        onAutoRefresh = onAutoRefresh,
        onUploadIssueAttachment = onUploadIssueAttachment,
        onUpdateIssueDraft = onUpdateIssueDraft,
        onClearIssueDraft = onClearIssueDraft,
        onAppendIssueDraftAttachment = onAppendIssueDraftAttachment,
        onCreateIssue = onCreateIssue,
        onUpdateIssueStatus = onUpdateIssueStatus,
        onUpdateIssue = onUpdateIssue,
        onDiscussIssue = onDiscussIssue,
        onUpdateIdeaDraft = onUpdateIdeaDraft,
        onClearIdeaDraft = onClearIdeaDraft,
        onAppendIdeaDraftAttachment = onAppendIdeaDraftAttachment,
        onCreateIdea = onCreateIdea,
        onUpdateIdeaStatus = onUpdateIdeaStatus,
        onUpdateIdea = onUpdateIdea,
        onDiscussIdea = onDiscussIdea,
        onPromoteIdeaToIssue = onPromoteIdeaToIssue,
        onSettleMission = onSettleMission,
        onHaltMission = onHaltMission,
        onJumpToSession = onJumpToSession,
        onDismiss = onDismiss
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectHubSheet(
    state: AgentPocketUiState,
    store: PocketStore,
    initialTab: Int = 0,
    initialProject: String? = null,
    onRefresh: () -> Unit,
    onAutoRefresh: () -> Unit = onRefresh,
    onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearIssueDraft: () -> Unit,
    onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit = { _, _ -> },
    onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit = { _, _, _, _, _, _, _ -> },
    onDiscussIssue: (BacklogModels.IssueItem) -> Unit = {},
    onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearIdeaDraft: () -> Unit,
    onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit = {},
    onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit = { id, _, _, _, st -> onUpdateIdeaStatus(id, st) },
    onDiscussIdea: (BacklogModels.IdeaItem) -> Unit = {},
    onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    onJumpToSession: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ProjectHubHost(
        inWindowKeepAlive = false,
        visible = true,
        openNonce = 0,
        hubKey = "",
        retainedVisits = emptySet(),
        state = state,
        store = store,
        initialTab = initialTab,
        initialProject = initialProject,
        onRefresh = onRefresh,
        onAutoRefresh = onAutoRefresh,
        onUploadIssueAttachment = onUploadIssueAttachment,
        onUpdateIssueDraft = onUpdateIssueDraft,
        onClearIssueDraft = onClearIssueDraft,
        onAppendIssueDraftAttachment = onAppendIssueDraftAttachment,
        onCreateIssue = onCreateIssue,
        onUpdateIssueStatus = onUpdateIssueStatus,
        onUpdateIssue = onUpdateIssue,
        onDiscussIssue = onDiscussIssue,
        onUpdateIdeaDraft = onUpdateIdeaDraft,
        onClearIdeaDraft = onClearIdeaDraft,
        onAppendIdeaDraftAttachment = onAppendIdeaDraftAttachment,
        onCreateIdea = onCreateIdea,
        onUpdateIdeaStatus = onUpdateIdeaStatus,
        onUpdateIdea = onUpdateIdea,
        onDiscussIdea = onDiscussIdea,
        onPromoteIdeaToIssue = onPromoteIdeaToIssue,
        onSettleMission = onSettleMission,
        onHaltMission = onHaltMission,
        onJumpToSession = onJumpToSession,
        onDismiss = onDismiss
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectHubHost(
    inWindowKeepAlive: Boolean,
    visible: Boolean,
    openNonce: Int,
    hubKey: String,
    retainedVisits: Set<String>,
    externalPages: SaveableStateHolder? = null,
    externalVisitStore: ProjectHubKeepAliveSessionStore? = null,
    onKeepAliveExitFinished: () -> Unit = {},
    state: AgentPocketUiState,
    store: PocketStore,
    initialTab: Int,
    initialProject: String?,
    onRefresh: () -> Unit,
    onAutoRefresh: () -> Unit,
    onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearIssueDraft: () -> Unit,
    onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit,
    onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit,
    onDiscussIssue: (BacklogModels.IssueItem) -> Unit,
    onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearIdeaDraft: () -> Unit,
    onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit,
    onDiscussIdea: (BacklogModels.IdeaItem) -> Unit,
    onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    onJumpToSession: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val hub = state.projectHub
    val hubSettings = com.lumi.agentpocket.core.theme.LocalEngineeringHubController.current
    val canWrite = state.offlineDemoMode || hubSettings.checked
    val localLabel = stringResource(R.string.hub_local_project)
    val localProjects = remember(hubSettings.localLedger, state.projects, hub.issues, hub.ideas, initialProject, localLabel) {
        if (hubSettings.localLedger) buildList {
            add("local" to localLabel)
            initialProject?.takeIf { it.isNotBlank() }?.let { add(it to it) }
            state.projects.forEach { if (!it.id.isNullOrBlank()) add(it.id to it.name.orEmpty().ifBlank { it.id }) }
            (hub.issues.map { it.project } + hub.ideas.map { it.project }).filter(String::isNotBlank).forEach { add(it to it) }
        }.distinctBy { it.first } else null
    }
    val summary = remember(hub) { hub.summary() }
    val effectiveMissions = remember(hub) { hub.effectiveMissions() }
    val hubOverview = remember(hub.issues, hub.ideas, hub.batches) {
        BacklogModels.hubOverview(hub.issues, hub.ideas, hub.batches)
    }
    val night = state.nightMode
    val palette = state.themePalette
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val (paper, inkMain, inkSub, accent, glassEdge) = theme

    // Keep list scroll and expanded cards warm across open/close cycles without Dialog teardown.
    val pages = externalPages ?: rememberSaveableStateHolder()
    val visitStore = externalVisitStore ?: remember { ProjectHubKeepAliveSessionStore() }
    val initialSnapshot = remember(inWindowKeepAlive, hubKey, initialTab) {
        if (inWindowKeepAlive) visitStore.resolveOnOpen(hubKey, initialTab)
        else HubVisitSnapshot(navStack = HubBackStack.initial(initialTab))
    }
    var navStack by rememberSaveable(stateSaver = HubBackStack.Saver) {
        mutableStateOf(initialSnapshot.navStack)
    }
    var issueFilter by rememberSaveable { mutableStateOf(initialSnapshot.issueFilter) }
    var ideaFilter by rememberSaveable { mutableStateOf(initialSnapshot.ideaFilter) }
    var openedIdeas by rememberSaveable { mutableStateOf(initialSnapshot.openedIdeas) }
    var showCreateMenu by remember { mutableStateOf(false) }
    var showCreateIssue by remember { mutableStateOf(false) }
    var showCreateIdea by remember { mutableStateOf(false) }
    var editingIssue by remember { mutableStateOf<BacklogModels.IssueItem?>(null) }
    var editingIdea by remember { mutableStateOf<BacklogModels.IdeaItem?>(null) }
    var pendingSettle by remember { mutableStateOf<PendingSettleRequest?>(null) }
    var pendingHalt by remember { mutableStateOf<PendingHaltRequest?>(null) }
    var inspectingMissionId by remember { mutableStateOf<String?>(null) }
    var previewAttachment by remember { mutableStateOf<SharedAttachment?>(null) }
    var coordinatorBindings by remember(store) { mutableStateOf(ProjectCoordinatorStore.readAll(store)) }
    var coordinatorPickerProject by remember { mutableStateOf<String?>(null) }
    var pendingHandoff by remember { mutableStateOf<PendingCoordinatorHandoff?>(null) }

    if (inWindowKeepAlive) {
        LaunchedEffect(visible, openNonce, hubKey, initialTab) {
            if (visible) {
                val restored = visitStore.resolveOnOpen(hubKey, initialTab)
                navStack = restored.navStack
                issueFilter = restored.issueFilter
                ideaFilter = restored.ideaFilter
                openedIdeas = restored.openedIdeas
                showCreateMenu = false
                coordinatorBindings = ProjectCoordinatorStore.readAll(store)
            } else {
                showCreateMenu = false
            }
        }
        LaunchedEffect(visible, hubKey, navStack, issueFilter, ideaFilter, openedIdeas) {
            if (visible && hubKey.isNotBlank()) {
                visitStore.record(
                    hubKey = hubKey,
                    snapshot = HubVisitSnapshot(
                        navStack = navStack,
                        issueFilter = issueFilter,
                        ideaFilter = ideaFilter,
                        openedIdeas = openedIdeas
                    )
                )
            }
        }
        LaunchedEffect(retainedVisits) {
            visitStore.retainOnly(retainedVisits)
        }
    }

    val currentPage = navStack.current
    val ideaPage = LocalThemeDocument.current?.ideas
    val selectedIdeaKey = openedIdeas.lastOrNull()
    val showingIdeaDetail = currentPage == HubPage.Ideas && ideaPage != null && selectedIdeaKey != null &&
        hub.ideas.any { it.hubKey == selectedIdeaKey }
    val activeMissionMembers = summary.attentionMembers + summary.workingMembers + summary.standbyMembers
    val overviewProjectId = remember(initialProject, state.activeSession, hub.issues, hub.ideas, hub.issueDraft.project) {
        initialProject?.takeIf { it.isNotBlank() }?.let(ProjectCoordinatorStore::normalizeProjectKey)
            ?: ProjectCoordinatorStore.resolveOverviewProjectId(
                activeSession = state.activeSession,
                issues = hub.issues,
                ideas = hub.ideas,
                draftProject = hub.issueDraft.project
            )
    }
    val overviewCoordinator = remember(overviewProjectId, coordinatorBindings, state.sessions, effectiveMissions) {
        ProjectCoordinatorStore.resolveCoordinator(
            projectId = overviewProjectId,
            bindings = coordinatorBindings,
            sessions = state.sessions,
            missions = effectiveMissions
        )
    }
    val overviewCoordinatorRunning = remember(overviewCoordinator, state.sessions) {
        val sid = overviewCoordinator?.sessionId ?: return@remember false
        val statusLower = state.sessions.firstOrNull { it.id == sid }?.status?.trim()?.lowercase().orEmpty()
        statusLower in setOf("running", "streaming", "working")
    }

    LaunchedEffect(currentPage) { showCreateMenu = false }
    LaunchedEffect(visible, openNonce) {
        if (!visible) return@LaunchedEffect
        delay(320L)
        onAutoRefresh()
    }

    val requestIssueHandoff: (BacklogModels.IssueItem) -> Unit = { issue ->
        val resolved = ProjectCoordinatorStore.resolveCoordinator(
            projectId = issue.project,
            bindings = coordinatorBindings,
            sessions = state.sessions,
            fallbackCoordinatorSessionId = issue.coordinatorSessionId,
            fallbackCoordinatorLabel = issue.coordinatorLabel,
            missions = effectiveMissions
        )
        if (resolved != null) {
            onDiscussIssue(issue)
        } else {
            pendingHandoff = PendingCoordinatorHandoff.Issue(issue)
            coordinatorPickerProject = ProjectCoordinatorStore.normalizeProjectKey(issue.project)
        }
    }
    val requestIdeaHandoff: (BacklogModels.IdeaItem) -> Unit = { idea ->
        val resolved = ProjectCoordinatorStore.resolveCoordinator(
            projectId = idea.project,
            bindings = coordinatorBindings,
            sessions = state.sessions,
            missions = effectiveMissions
        )
        if (resolved != null) {
            onDiscussIdea(idea)
        } else {
            pendingHandoff = PendingCoordinatorHandoff.Idea(idea)
            coordinatorPickerProject = ProjectCoordinatorStore.normalizeProjectKey(idea.project)
        }
    }

    val requestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit = { mission, memberIds ->
        if (mission.hasCodeWorkerToSettle(memberIds)) {
            pendingSettle = PendingSettleRequest(mission, memberIds)
        } else {
            onSettleMission(mission.missionId, memberIds, false)
        }
    }
    val requestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit = { mission, member ->
        pendingHalt = PendingHaltRequest(mission, member)
    }
    val jumpToSession: (String) -> Unit = { sid ->
        onDismiss()
        onJumpToSession(sid)
    }

    val handleBackPress: () -> Unit = {
        if (showingIdeaDetail) openedIdeas = emptyList() else navStack = navStack.popOrDismiss().first
    }

    val sheetContent: @Composable ColumnScope.() -> Unit = {
        HubSheetFrame(ideaPage.takeIf { currentPage == HubPage.Ideas }) { ideaContainer ->
            // L1 Top Bar: Root Overview header <-> Subpage drill-down navigation header
            val headerControlHeight = if (paper) 30.dp else 32.dp
            val navEasing = FastOutSlowInEasing
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                AnimatedContent(
                    targetState = currentPage,
                    modifier = Modifier.weight(1f),
                    transitionSpec = {
                        val goingForward = navStack.lastDirection == HubNavDirection.Forward ||
                            (initialState == HubPage.Overview && targetState != HubPage.Overview)
                        val goingBack = navStack.lastDirection == HubNavDirection.Backward ||
                            (initialState != HubPage.Overview && targetState == HubPage.Overview)
                        when {
                            goingForward -> (
                                slideInHorizontally(tween(190, easing = navEasing)) { it / 6 } +
                                    fadeIn(tween(190, easing = navEasing))
                                ).togetherWith(
                                slideOutHorizontally(tween(150, easing = navEasing)) { -it / 8 } +
                                    fadeOut(tween(130, easing = navEasing))
                            )
                            goingBack -> (
                                slideInHorizontally(tween(190, easing = navEasing)) { -it / 6 } +
                                    fadeIn(tween(190, easing = navEasing))
                                ).togetherWith(
                                slideOutHorizontally(tween(150, easing = navEasing)) { it / 8 } +
                                    fadeOut(tween(130, easing = navEasing))
                            )
                            else -> fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                        }.using(SizeTransform(clip = false))
                    },
                    label = "hub_top_bar_transition"
                ) { page ->
                    if (page == HubPage.Overview) {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            if (paper) {
                                Text(
                                    text = "PROJECT FOLIO",
                                    fontSize = 9.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.1.sp,
                                    color = JournalPaper.margin(night)
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.hub_title),
                                    fontSize = 19.sp,
                                    lineHeight = 24.sp,
                                    letterSpacing = (-0.2).sp,
                                    fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                                    fontWeight = FontWeight.Bold,
                                    color = inkMain,
                                    maxLines = 1
                                )
                                if (hub.loading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.6.dp,
                                        color = accent
                                    )
                                }
                            }
                            Text(
                                text = hub.statusHint.ifBlank { stringResource(R.string.hub_status_overview_fallback) },
                                lineHeight = 14.sp,
                                fontSize = 11.sp,
                                color = if (hub.remoteAvailable && !hub.hasAnySectionError()) {
                                    inkSub.copy(alpha = 0.85f)
                                } else if (paper) {
                                    JournalPaper.warn(night)
                                } else {
                                    DreamColors.Warn
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        val pageLabel = stringResource(page.labelRes)
                        val subCount = when (page) {
                            HubPage.Issues -> summary.openIssues
                            HubPage.Ideas -> summary.activeIdeas
                            HubPage.Swarm -> activeMissionMembers
                            HubPage.Overview -> 0
                        }
                        val subTitle = when {
                            subCount <= 0 -> pageLabel
                            subCount > 99 -> "$pageLabel · 99+"
                            else -> "$pageLabel · $subCount"
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            HubBackButton(
                                label = stringResource(if (showingIdeaDetail) R.string.hub_back_to_ideas else R.string.hub_page_overview),
                                height = headerControlHeight,
                                night = night,
                                theme = theme,
                                onClick = {
                                    if (showingIdeaDetail) openedIdeas = emptyList() else navStack = navStack.goToOverview()
                                }
                            )
                            Text(
                                text = subTitle,
                                fontSize = 17.sp,
                                lineHeight = 22.sp,
                                letterSpacing = (-0.2).sp,
                                fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                                fontWeight = FontWeight.Bold,
                                color = inkMain,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (hub.loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.6.dp,
                                    color = accent
                                )
                            }
                        }
                    }
                }

                // Right-side primary capture CTA + Close (decluttered: no permanent refresh circle button)
                val ctaColor = if (paper) JournalPaper.margin(night) else accent
                val ctaShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                if (canWrite) when (currentPage) {
                    HubPage.Overview -> {
                        val hasIssueDraft = hub.issueDraft.hasContent()
                        val hasIdeaDraft = hub.ideaDraft.hasContent()
                        val hasAnyDraft = hasIssueDraft || hasIdeaDraft
                        val draftLabel = stringResource(R.string.hub_cta_draft)
                        Box {
                            HubHeaderCtaPill(
                                label = if (hasAnyDraft) draftLabel else stringResource(R.string.hub_cta_record),
                                hasDraft = hasAnyDraft,
                                height = headerControlHeight,
                                paper = paper,
                                night = night,
                                ctaColor = ctaColor,
                                ctaShape = ctaShape,
                                onClick = { showCreateMenu = true }
                            )
                            AdaptiveDropdownMenu(
                                expanded = showCreateMenu,
                                onDismissRequest = { showCreateMenu = false },
                                night = night,
                                palette = palette,
                                paper = paper,
                                minWidth = 172.dp,
                                maxWidth = 224.dp
                            ) {
                                AdaptiveDropdownMenuItem(
                                    label = stringResource(R.string.hub_menu_new_issue),
                                    leadingIcon = { AdaptiveMenuIcons.IssueFlag(it) },
                                    trailing = if (hasIssueDraft) {
                                        { HubTagPill(draftLabel, if (paper) JournalPaper.warn(night) else DreamColors.Warn, night) }
                                    } else null,
                                    onClick = {
                                        showCreateMenu = false
                                        showCreateIssue = true
                                    }
                                )
                                AdaptiveDropdownMenuItem(
                                    label = stringResource(R.string.hub_menu_new_idea),
                                    leadingIcon = { AdaptiveMenuIcons.IdeaSpark(it) },
                                    trailing = if (hasIdeaDraft) {
                                        { HubTagPill(draftLabel, if (paper) JournalPaper.warn(night) else DreamColors.Warn, night) }
                                    } else null,
                                    onClick = {
                                        showCreateMenu = false
                                        showCreateIdea = true
                                    }
                                )
                            }
                        }
                        Spacer(Modifier.width(7.dp))
                    }
                    HubPage.Issues -> {
                        val hasDraft = hub.issueDraft.hasContent()
                        HubHeaderCtaPill(
                            label = stringResource(if (hasDraft) R.string.hub_cta_draft else R.string.hub_cta_new),
                            hasDraft = hasDraft,
                            height = headerControlHeight,
                            paper = paper,
                            night = night,
                            ctaColor = ctaColor,
                            ctaShape = ctaShape,
                            onClick = { showCreateIssue = true }
                        )
                        Spacer(Modifier.width(7.dp))
                    }
                    HubPage.Ideas -> {
                        ProjectIdeaHubMenu(overviewProjectId, night, palette)
                        val hasDraft = hub.ideaDraft.hasContent()
                        HubHeaderCtaPill(
                            label = stringResource(if (hasDraft) R.string.hub_cta_draft else R.string.hub_cta_new),
                            hasDraft = hasDraft,
                            height = headerControlHeight,
                            paper = paper,
                            night = night,
                            ctaColor = ctaColor,
                            ctaShape = ctaShape,
                            onClick = { showCreateIdea = true }
                        )
                        Spacer(Modifier.width(7.dp))
                    }
                    HubPage.Swarm -> Unit
                }

                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            if (paper) {
                JournalEditorialRule(night = night)
            }

            if (!canWrite) Text(stringResource(R.string.hub_cached_status), color = inkSub, modifier = Modifier.padding(12.dp))
            SectionSyncErrorBanner(
                selectedTab = currentPage.tabIndex,
                sectionErrors = hub.sectionErrors,
                loading = hub.loading,
                night = night,
                inkMain = inkMain,
                inkSub = inkSub,
                onRetry = onRefresh
            )

            val issueCard: @Composable (BacklogModels.IssueItem, Boolean, HubGroupPosition) -> Unit = { issue, working, pos ->
                IssueCard(
                    issue = issue,
                    sessions = state.sessions,
                    store = store,
                    night = night,
                    theme = theme,
                    onPreview = { previewAttachment = it },
                    onJump = jumpToSession,
                    onUpdateStatus = onUpdateIssueStatus,
                    onEdit = { editingIssue = it },
                    onDiscuss = requestIssueHandoff,
                    workingRow = working,
                    writable = canWrite,
                    position = pos
                )
            }
            val ideaCard: @Composable (BacklogModels.IdeaItem, HubGroupPosition, HubIdeaDetailSpec?) -> Unit = { idea, pos, detail ->
                IdeaCard(
                    idea, store, idea.id in hub.pendingIdeaStatusUpdates, night, theme,
                    { previewAttachment = it }, onUpdateIdeaStatus, { editingIdea = it }, requestIdeaHandoff, onPromoteIdeaToIssue,
                    position = pos, detail = detail, writable = canWrite,
                    expanded = (idea.hubKey in openedIdeas).takeIf { currentPage == HubPage.Ideas },
                    onExpandedChange = { open ->
                        if (currentPage == HubPage.Ideas) {
                            openedIdeas = if (open) openedIdeas + idea.hubKey else openedIdeas - idea.hubKey
                        }
                    }
                )
            }
            val pageDurationMs = 220
            AnimatedContent(
                targetState = currentPage,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                transitionSpec = {
                    val isForward = navStack.lastDirection == HubNavDirection.Forward ||
                        (initialState == HubPage.Overview && targetState != HubPage.Overview)
                    val isBackward = navStack.lastDirection == HubNavDirection.Backward ||
                        (initialState != HubPage.Overview && targetState == HubPage.Overview)
                    when {
                        isForward -> (
                            slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                                fadeIn(tween(pageDurationMs, easing = navEasing))
                            ).togetherWith(
                            slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                                fadeOut(tween(160, easing = navEasing))
                        )
                        isBackward -> (
                            slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                                fadeIn(tween(pageDurationMs, easing = navEasing))
                            ).togetherWith(
                            slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                                fadeOut(tween(160, easing = navEasing))
                        )
                        else -> fadeIn(tween(170, easing = navEasing)).togetherWith(fadeOut(tween(140, easing = navEasing)))
                    }.using(SizeTransform(clip = true))
                },
                label = "hub_page_transition"
            ) { page ->
                pages.SaveableStateProvider(page.tabIndex) {
                    when (page) {
                        HubPage.Overview -> HubOverviewSection(
                            overview = hubOverview,
                            summary = summary,
                            night = night,
                            theme = theme,
                            coordinatorStrip = {
                                HubCoordinatorStrip(
                                    resolved = overviewCoordinator,
                                    isCoordinatorRunning = overviewCoordinatorRunning,
                                    night = night,
                                    theme = theme,
                                    onClick = {
                                        pendingHandoff = null
                                        coordinatorPickerProject = overviewProjectId
                                    }
                                )
                            },
                            issueCard = issueCard,
                            ideaCard = { idea, position -> ideaCard(idea, position, null) },
                            openIssues = { filter ->
                                issueFilter = filter
                                navStack = navStack.push(HubPage.Issues)
                            },
                            openIdeas = { filter ->
                                ideaFilter = filter
                                navStack = navStack.push(HubPage.Ideas)
                            },
                            openSwarm = {
                                navStack = navStack.push(HubPage.Swarm)
                            }
                        )
                        HubPage.Issues -> IssuesAndBatchesTab(
                            issues = hub.issues,
                            batches = hub.batches,
                            filter = issueFilter,
                            onFilterChange = { issueFilter = it },
                            night = night,
                            theme = theme
                        ) { issue, pos ->
                            issueCard(issue, false, pos)
                        }
                        HubPage.Ideas -> IdeasPoolTab(
                            ideas = hub.ideas,
                            filter = ideaFilter,
                            onFilterChange = { filter ->
                                ideaFilter = filter
                                if (ideaPage != null) openedIdeas = emptyList()
                            },
                            night = night,
                            theme = theme,
                            palette = palette,
                            page = ideaPage,
                            container = ideaContainer,
                            selectedKey = selectedIdeaKey,
                            onSelect = { openedIdeas = listOf(it) },
                            ideaCard = ideaCard
                        )
                        HubPage.Swarm -> SwarmMonitorTab(
                            allMissions = effectiveMissions,
                            missionSummary = remember(hub.missions, hub.missionSummary) { hub.effectiveMissionSummary() },
                            swarmAlerts = hub.swarmAlerts,
                            lastMissionReceipts = hub.lastMissionReceipts,
                            night = night,
                            inkMain = inkMain,
                            inkSub = inkSub,
                            accent = accent,
                            glassEdge = glassEdge,
                            onJumpToSession = jumpToSession,
                            onRequestSettle = requestSettle,
                            onRequestHalt = requestHalt,
                            onInspectAllMembers = { mission ->
                                inspectingMissionId = mission.missionId
                            }
                        )
                    }
                }
            }
        }
    }

    if (inWindowKeepAlive) {
        BackHandler(enabled = visible) {
            if (showingIdeaDetail || navStack.canPop) {
                handleBackPress()
            } else {
                onDismiss()
            }
        }
        ProjectHubInWindowSheetContainer(
            visible = visible,
            paper = paper,
            night = night,
            palette = palette,
            inkMain = inkMain,
            accent = accent,
            onDismiss = onDismiss,
            onExitFinished = onKeepAliveExitFinished,
            content = sheetContent
        )
    } else {
        AdaptiveThemeBottomSheet(
            onDismissRequest = onDismiss,
            night = night,
            palette = palette,
            cornerRadius = 30.dp,
            glassContainerColor = DreamColors.glassSheet(night, palette).copy(alpha = 1f),
            interceptBackPress = showingIdeaDetail || navStack.canPop,
            onBackPress = handleBackPress,
            content = sheetContent
        )
    }

    val inspectingMission = remember(inspectingMissionId, effectiveMissions) {
        val targetId = inspectingMissionId ?: return@remember null
        effectiveMissions.firstOrNull { it.missionId == targetId }
    }
    if (inspectingMission != null) {
        MissionMembersSheet(
            mission = inspectingMission,
            night = night,
            palette = palette,
            onJumpToSession = { sid ->
                inspectingMissionId = null
                onDismiss()
                onJumpToSession(sid)
            },
            onRequestSettle = requestSettle,
            onRequestHalt = requestHalt,
            onDismiss = { inspectingMissionId = null }
        )
    }

    if (canWrite && showCreateIssue) {
        QuickCaptureIssueSheet(
            draft = hub.issueDraft,
            localProjects = localProjects,
            initialProject = initialProject,
            store = store,
            night = night,
            palette = palette,
            onUpdateDraft = onUpdateIssueDraft,
            onClearDraft = onClearIssueDraft,
            onAttachmentUploaded = onAppendIssueDraftAttachment,
            onUploadAttachment = onUploadIssueAttachment,
            onPreviewAttachment = { previewAttachment = it },
            onSubmit = { project, title, desc, severity, module, evidenceRef, notifyCoordinator ->
                showCreateIssue = false
                onCreateIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)
            },
            onDismiss = { showCreateIssue = false }
        )
    }

    if (canWrite && showCreateIdea) {
        QuickCaptureIdeaSheet(
            draft = hub.ideaDraft,
            localProjects = localProjects,
            initialProject = initialProject,
            store = store,
            night = night,
            palette = palette,
            onUpdateDraft = onUpdateIdeaDraft,
            onClearDraft = onClearIdeaDraft,
            onAttachmentUploaded = onAppendIdeaDraftAttachment,
            onUploadAttachment = onUploadIssueAttachment,
            onPreviewAttachment = { previewAttachment = it },
            onSubmit = { project, title, notes, tags ->
                showCreateIdea = false
                onCreateIdea(project, title, notes, tags)
            },
            onDismiss = { showCreateIdea = false }
        )
    }

    editingIssue?.takeIf { canWrite }?.let { targetIssue ->
        EditIssueSheet(
            issue = targetIssue,
            store = store,
            night = night,
            palette = palette,
            onUploadAttachment = onUploadIssueAttachment,
            onPreviewAttachment = { previewAttachment = it },
            onSubmit = { title, desc, severity, module, nextStatus, evidenceRef ->
                editingIssue = null
                onUpdateIssue(targetIssue.id, title, desc, severity, module, nextStatus, evidenceRef)
            },
            onDismiss = { editingIssue = null }
        )
    }

    editingIdea?.takeIf { canWrite }?.let { targetIdea ->
        EditIdeaSheet(
            idea = targetIdea,
            store = store,
            night = night,
            palette = palette,
            onUploadAttachment = onUploadIssueAttachment,
            onPreviewAttachment = { previewAttachment = it },
            onSubmit = { title, notes, tags, nextStatus ->
                editingIdea = null
                onUpdateIdea(targetIdea.id, title, notes, tags, nextStatus)
            },
            onDismiss = { editingIdea = null }
        )
    }

    previewAttachment?.let { att ->
        val ctx = LocalContext.current
        AttachmentPreview(attachment = att, loadFile = { PocketAttachmentClient.fetchAttachment(ctx, store, it) }, onClose = { previewAttachment = null })
    }

    pendingSettle?.let { request ->
        MissionSettleDialog(request, accent, onDismiss = { pendingSettle = null }) { archive ->
            pendingSettle = null
            onSettleMission(request.mission.missionId, request.memberIds, archive)
        }
    }
    pendingHalt?.let { request ->
        MissionHaltDialog(request.member, onDismiss = { pendingHalt = null }) {
            pendingHalt = null
            onHaltMission(request.mission.missionId, listOf(request.member.memberId))
        }
    }

    coordinatorPickerProject?.let { targetProject ->
        val currentBoundId = ProjectCoordinatorStore.resolveCoordinator(
            projectId = targetProject,
            bindings = coordinatorBindings,
            sessions = state.sessions,
            missions = hub.effectiveMissions()
        )?.sessionId
        val activePending = pendingHandoff
        HubCoordinatorPickerSheet(
            projectId = targetProject,
            sessions = state.sessions,
            currentBoundSessionId = currentBoundId,
            pendingItemLabel = activePending?.itemLabel,
            night = night,
            palette = palette,
            onSelect = { chosenSession ->
                val sid = chosenSession.id.orEmpty()
                val title = chosenSession.displayTitle?.takeIf { it.isNotBlank() } ?: BacklogModels.shortSessionTag(sid)
                coordinatorBindings = ProjectCoordinatorStore.save(store, targetProject, sid, title)
                coordinatorPickerProject = null
                val handoff = pendingHandoff
                pendingHandoff = null
                when (handoff) {
                    is PendingCoordinatorHandoff.Issue -> onDiscussIssue(handoff.issue)
                    is PendingCoordinatorHandoff.Idea -> onDiscussIdea(handoff.idea)
                    null -> Unit
                }
            },
            onClearBinding = if (coordinatorBindings.containsKey(ProjectCoordinatorStore.normalizeProjectKey(targetProject))) {
                {
                    coordinatorBindings = ProjectCoordinatorStore.clear(store, targetProject)
                    coordinatorPickerProject = null
                    pendingHandoff = null
                }
            } else {
                null
            },
            onDismiss = {
                coordinatorPickerProject = null
                pendingHandoff = null
            }
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ProjectHubInWindowSheetContainer(
    visible: Boolean,
    paper: Boolean,
    night: Boolean,
    palette: String,
    inkMain: Color,
    accent: Color,
    onDismiss: () -> Unit,
    onExitFinished: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnExitFinished by rememberUpdatedState(onExitFinished)
    val offsetPx = remember { Animatable(4000f) }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    var hasMeasured by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    LaunchedEffect(visible, hasMeasured) {
        if (!hasMeasured) {
            if (!visible) latestOnExitFinished()
            return@LaunchedEffect
        }
        if (visible) {
            if (offsetPx.value > sheetHeightPx) {
                offsetPx.snapTo(sheetHeightPx)
            }
            offsetPx.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = if (reduceMotion) 80 else 220,
                    easing = FastOutSlowInEasing
                )
            )
        } else {
            val target = if (sheetHeightPx > 1f) sheetHeightPx else 4000f
            offsetPx.animateTo(
                targetValue = target,
                animationSpec = tween(
                    durationMillis = if (reduceMotion) 70 else 190,
                    easing = FastOutSlowInEasing
                )
            )
            latestOnExitFinished()
        }
    }

    val isInteractive = visible && hasMeasured
    val maxScrimAlpha = if (paper) {
        if (night) 0.54f else 0.28f
    } else {
        if (night) 0.56f else 0.30f
    }
    val scrimColor = if (paper) Color(0xFF14110E) else Color.Black

    fun snapOffset(next: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            offsetPx.snapTo(next)
        }
    }

    fun settleAfterDrag(velocityY: Float) {
        val h = sheetHeightPx
        if (!visible || h <= 1f) return
        if (velocityY > 1100f || offsetPx.value > h * 0.24f) {
            latestOnDismiss()
        } else {
            scope.launch {
                offsetPx.animateTo(
                    targetValue = 0f,
                    initialVelocity = velocityY,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
        }
    }

    val handleDragState = rememberDraggableState { delta ->
        if (!visible || sheetHeightPx <= 1f) return@rememberDraggableState
        val next = (offsetPx.value + delta).coerceIn(0f, sheetHeightPx)
        snapOffset(next)
    }

    val sheetNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!visible || sheetHeightPx <= 1f || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                val cur = offsetPx.value
                if (cur > 0.5f && dy != 0f) {
                    val next = (cur + dy).coerceIn(0f, sheetHeightPx)
                    val consumed = next - cur
                    snapOffset(next)
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!visible || sheetHeightPx <= 1f || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    val cur = offsetPx.value
                    val next = (cur + dy).coerceIn(0f, sheetHeightPx)
                    val consumedY = next - cur
                    snapOffset(next)
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!visible || sheetHeightPx <= 1f) return Velocity.Zero
                if (offsetPx.value > 0.5f) {
                    settleAfterDrag(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!visible || sheetHeightPx <= 1f) return Velocity.Zero
                if (offsetPx.value > 0.5f) {
                    settleAfterDrag(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!isInteractive) {
                    Modifier
                        .focusProperties { canFocus = false }
                        .semantics { invisibleToUser() }
                } else {
                    Modifier
                }
            )
    ) {
        if (hasMeasured) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val h = sheetHeightPx
                        val progress = if (h > 1f) {
                            (1f - (offsetPx.value / h)).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        alpha = maxScrimAlpha * progress
                    }
                    .background(scrimColor)
                    .then(
                        if (isInteractive) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { latestOnDismiss() }
                            )
                        } else {
                            Modifier
                        }
                    )
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 12.dp)
                .then(if (visible) Modifier.imePadding() else Modifier)
                .nestedScroll(sheetNestedScroll)
                .onSizeChanged { sz ->
                    if (sz.height > 1) {
                        val measuredH = sz.height.toFloat()
                        sheetHeightPx = measuredH
                        if (!hasMeasured) {
                            snapOffset(measuredH)
                            hasMeasured = true
                        }
                    }
                }
                .graphicsLayer {
                    if (!hasMeasured) {
                        alpha = 0f
                        translationY = 4000f
                    } else {
                        alpha = 1f
                        translationY = offsetPx.value.coerceAtLeast(0f)
                    }
                }
                .then(
                    if (isInteractive) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                    } else {
                        Modifier
                    }
                )
        ) {
            if (paper) {
                val sheetShape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
                val ruleCol = JournalPaper.rule(night)
                val stampAccent = JournalPaper.stamp(palette, night)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(sheetShape)
                        .background(JournalPaper.page(night))
                        .drawBehind {
                            PaperTextureCache.baseBrush(night)?.let { drawRect(brush = it) }
                        }
                        .border(1.dp, ruleCol, sheetShape)
                        .navigationBarsPadding()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(stampAccent.copy(alpha = if (night) 0.72f else 0.85f))
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .then(
                                if (visible) {
                                    Modifier.draggable(
                                        state = handleDragState,
                                        orientation = Orientation.Vertical,
                                        onDragStopped = { velocity -> settleAfterDrag(velocity) }
                                    )
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 3.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(ruleCol)
                        )
                    }
                    content()
                }
            } else {
                val sheetShape = ContinuousRoundedRectangle(
                    topStart = 30.dp,
                    topEnd = 30.dp,
                    bottomStart = 0.dp,
                    bottomEnd = 0.dp
                )
                val sheetBg = DreamColors.glassSheet(night, palette).copy(alpha = 1f)
                val handleColor = inkMain.copy(alpha = if (night) 0.30f else 0.22f)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(sheetShape)
                        .background(sheetBg)
                        .liquidGlassSheetOverlay(
                            cornerRadius = 30.dp,
                            night = night,
                            accent = accent,
                            shape = sheetShape
                        )
                        .navigationBarsPadding()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .then(
                                if (visible) {
                                    Modifier.draggable(
                                        state = handleDragState,
                                        orientation = Orientation.Vertical,
                                        onDragStopped = { velocity -> settleAfterDrag(velocity) }
                                    )
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 4.dp)
                                .clip(ContinuousCapsule)
                                .background(handleColor)
                        )
                    }
                    content()
                }
            }
        }
    }
}

@Composable
private fun HubSheetFrame(page: IdeaPage?, content: @Composable ColumnScope.(IdeaContainer?) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val container = page?.container(maxWidth)
        val height = when (container) {
            IdeaContainer.Drawer -> 0.76f
            IdeaContainer.Page, IdeaContainer.Split -> 1f
            null -> 0.90f
        }
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(height).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) { content(container) }
    }
}

@Composable
private fun HubBackButton(
    label: String,
    height: Dp,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onClick: () -> Unit
) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val backDesc = stringResource(R.string.hub_cd_back_to, label)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .height(height)
            .clip(shape)
            .then(
                if (theme.paper) {
                    Modifier.journalIconButton(night = night, cornerRadius = 6.dp)
                } else {
                    Modifier
                        .background(theme.pillIdleBg)
                        .border(0.85.dp, theme.edge, shape)
                }
            )
            .semantics { contentDescription = backDesc }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 10.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint = theme.inkMain,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = theme.inkMain,
            maxLines = 1
        )
    }
}

@Composable
private fun HubHeaderCtaPill(
    label: String,
    hasDraft: Boolean,
    height: Dp,
    paper: Boolean,
    night: Boolean,
    ctaColor: Color,
    ctaShape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(height)
            .clip(ctaShape)
            .background(if (paper) ctaColor else ctaColor.copy(alpha = if (night) 0.22f else 0.12f))
            .border(0.8.dp, if (paper) ctaColor else ctaColor.copy(alpha = if (night) 0.44f else 0.30f), ctaShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp)
    ) {
        val paperOnCta = if (paper) JournalPaper.onSeal(night) else ctaColor
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (hasDraft) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (paper) JournalPaper.warn(night) else DreamColors.Warn)
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = paperOnCta,
                    modifier = Modifier.size(13.5.dp)
                )
            }
            Text(
                text = label,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = paperOnCta,
                maxLines = 1
            )
        }
    }
}
