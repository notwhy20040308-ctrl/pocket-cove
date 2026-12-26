package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun ProjectHubModalOverlays(
    state: HubSheetState,
    effectiveMissions: List<BacklogModels.MissionItem>,
    store: PocketStore,
    accent: Color,
    modals: HubModalState,
    actions: HubSheetActions,
    selectedProject: String? = null,
    projectOptions: List<HubProjectScopeOption> = emptyList(),
    onRecordProjectOperation: (String) -> Unit = {},
    onRequestSettle: (BacklogModels.MissionItem, List<String>?) -> Unit,
    onRequestHalt: (BacklogModels.MissionItem, BacklogModels.MissionMemberItem) -> Unit,
) {
    val hub = state.projectHub
    val night = state.nightMode
    val palette = state.themePalette

    val inspectingMission = remember(modals.inspectingMissionId, effectiveMissions) {
        val targetId = modals.inspectingMissionId ?: return@remember null
        effectiveMissions.firstOrNull { it.missionId == targetId }
    }
    if (inspectingMission != null) {
        MissionMembersSheet(
            mission = inspectingMission,
            night = night,
            palette = palette,
            onJumpToSession = { sid ->
                modals.inspectingMissionId = null
                actions.onDismiss()
                actions.onJumpToSession(sid)
            },
            onRequestSettle = onRequestSettle,
            onRequestHalt = onRequestHalt,
            onDismiss = { modals.inspectingMissionId = null }
        )
    }

    val inspectingCollabTopic = remember(modals.inspectingCollabTopicId, state.rawProjectHub.collabTopics, hub.collabTopics) {
        val targetId = modals.inspectingCollabTopicId ?: return@remember null
        hub.collabTopics.firstOrNull { it.id == targetId }
            ?: state.rawProjectHub.collabTopics.firstOrNull { it.id == targetId }
    }
    if (inspectingCollabTopic != null) {
        CollabTopicDetailSheet(
            summary = inspectingCollabTopic,
            collabOffline = hub.collabOffline,
            night = night,
            palette = palette,
            actions = actions,
            onJumpToAnchor = { target ->
                modals.inspectingCollabTopicId = null
                actions.onDismiss()
                actions.onJumpToAnchor(target)
            },
            onDismiss = { modals.inspectingCollabTopicId = null },
        )
    }

    val hubProjectChoices = remember(projectOptions, state.rawProjectHub, state.projects, state.sessions) {
        if (projectOptions.isNotEmpty()) {
            HubProjectScopeStore.toComposerProjectChoices(projectOptions)
        } else {
            buildHubProjectChoices(state.rawProjectHub, state.sessions, state.projects)
        }
    }
    val defaultComposerProject = remember(selectedProject, projectOptions, state.rawProjectHub.coordinators) {
        HubProjectScopeStore.resolveSubmitProjectName(
            selectedProjectKey = selectedProject,
            options = projectOptions,
            coordinators = state.rawProjectHub.coordinators,
        )
    }

    if (modals.showCreateIssue) {
        val effectiveIssueDraft = if (!hub.issueDraft.hasContent() && defaultComposerProject != null) {
            hub.issueDraft.copy(project = defaultComposerProject)
        } else {
            hub.issueDraft
        }
        QuickCaptureIssueSheet(
            draft = effectiveIssueDraft,
            store = store,
            night = night,
            palette = palette,
            availableProjects = hubProjectChoices,
            resetProject = defaultComposerProject ?: "agent-pocket",
            onUpdateDraft = actions.onUpdateIssueDraft,
            onClearDraft = actions.onClearIssueDraft,
            onAttachmentUploaded = actions.onAppendIssueDraftAttachment,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { project, title, desc, severity, module, evidenceRef, notifyCoordinator ->
                modals.showCreateIssue = false
                onRecordProjectOperation(project)
                actions.onCreateIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)
            },
            onDismiss = { modals.showCreateIssue = false }
        )
    }

    if (modals.showCreateIdea) {
        val effectiveIdeaDraft = if (!hub.ideaDraft.hasContent() && defaultComposerProject != null) {
            hub.ideaDraft.copy(project = defaultComposerProject)
        } else {
            hub.ideaDraft
        }
        QuickCaptureIdeaSheet(
            draft = effectiveIdeaDraft,
            store = store,
            night = night,
            palette = palette,
            availableProjects = hubProjectChoices,
            resetProject = defaultComposerProject ?: "agent-pocket",
            onUpdateDraft = actions.onUpdateIdeaDraft,
            onClearDraft = actions.onClearIdeaDraft,
            onAttachmentUploaded = actions.onAppendIdeaDraftAttachment,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { project, title, notes, tags ->
                modals.showCreateIdea = false
                onRecordProjectOperation(project)
                actions.onCreateIdea(project, title, notes, tags)
            },
            onDismiss = { modals.showCreateIdea = false }
        )
    }

    modals.editingIssue?.let { targetIssue ->
        EditIssueSheet(
            issue = targetIssue,
            store = store,
            night = night,
            palette = palette,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { title, desc, severity, module, nextStatus, evidenceRef ->
                modals.editingIssue = null
                actions.onUpdateIssue(targetIssue.id, title, desc, severity, module, nextStatus, evidenceRef)
            },
            onDismiss = { modals.editingIssue = null }
        )
    }

    modals.editingIdea?.let { targetIdea ->
        EditIdeaSheet(
            idea = targetIdea,
            store = store,
            night = night,
            palette = palette,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { title, notes, tags, nextStatus ->
                modals.editingIdea = null
                actions.onUpdateIdea(targetIdea.id, title, notes, tags, nextStatus)
            },
            onDismiss = { modals.editingIdea = null }
        )
    }

    modals.previewAttachment?.let { att ->
        val ctx = LocalContext.current
        AttachmentPreview(
            attachment = att,
            hostId = store.hostId,
            loadFile = { PocketAttachmentClient.fetchAttachment(ctx, store, it) },
            onClose = { modals.previewAttachment = null }
        )
    }

    modals.pendingSettle?.let { request ->
        MissionSettleDialog(request, accent, onDismiss = { modals.pendingSettle = null }) { archive ->
            modals.pendingSettle = null
            actions.onSettleMission(request.mission.missionId, request.memberIds, archive)
        }
    }

    modals.pendingHalt?.let { request ->
        MissionHaltDialog(request.member, onDismiss = { modals.pendingHalt = null }) {
            modals.pendingHalt = null
            actions.onHaltMission(request.mission.missionId, listOf(request.member.memberId))
        }
    }

    val target = modals.apmRoleDirectory
    if (target != null && modals.pendingHandoff == null) {
        val (alias, official) = target
        androidx.compose.runtime.key(store.hostId, alias, official.project, official.gatewayId) {
            LocalCoordinatorSheet(
                store, alias, state.sessions, modals, night, palette,
                open = { sid ->
                    modals.apmRoleDirectory = null
                    actions.onDismiss()
                    actions.onJumpToSession(sid)
                },
                close = { modals.apmRoleDirectory = null },
                official = official,
                refresh = actions.onRefresh,
            )
        }
    }
    val localProject = modals.localRoleProject.takeIf {
        target == null && manageLocalRoles(hub.coordinators, modals.pendingHandoff != null)
    }
    (modals.coordinatorPickerProject ?: localProject)?.let { targetProject ->
        val handoff = modals.pendingHandoff
        fun closePicker() {
            modals.localRoleProject = null
            modals.coordinatorPickerProject = null
            modals.pendingHandoff = null
        }
        fun openSession(sid: String) {
            closePicker()
            actions.onDismiss()
            actions.onJumpToSession(sid)
        }
        if (modals.coordinatorPickerProject == null && localProject != null) {
            LocalCoordinatorSheet(store, targetProject, state.sessions, modals, night, palette, ::openSession, ::closePicker)
        } else {
            HubCoordinatorPickerSheet(
                projectId = targetProject,
                sessions = state.sessions,
                currentBoundSessionId = null,
                pendingItemLabel = handoff?.itemLabel,
                night = night,
                palette = palette,
                onSelect = { chosen ->
                    val sid = chosen.id.orEmpty()
                    closePicker()
                    when (handoff) {
                        is PendingCoordinatorHandoff.Issue -> actions.onDiscussIssue(handoff.issue.copy(handoffSessionId = sid))
                        is PendingCoordinatorHandoff.Idea -> actions.onDiscussIdea(handoff.idea.copy(handoffSessionId = sid))
                        null -> openSession(sid)
                    }
                },
                onDismiss = ::closePicker,
            )
        }
    }
}

internal fun buildHubProjectChoices(
    hub: BacklogModels.ProjectHubState,
    sessions: List<PocketModels.SessionItem>,
    projects: List<TimelineModel.ProjectGroup> = emptyList(),
): List<Pair<String, String>> =
    HubProjectScopeStore.toComposerProjectChoices(
        HubProjectScopeStore.buildScopeOptions(hub, projects, sessions)
    )

internal fun resolveHubProjectChoices(
    availableProjects: List<Pair<String, String>>,
    currentProject: String,
): List<Pair<String, String>> {
    val base = if (availableProjects.isNotEmpty()) {
        availableProjects
    } else {
        listOf(
            "agent-pocket" to "AgentPocket",
            "AIProjectManager" to "APM",
        )
    }
    val trimmedCurrent = currentProject.trim()
    val currentKey = ProjectCoordinatorStore.normalizeProjectKey(trimmedCurrent)
    if (trimmedCurrent.isEmpty() || base.any {
            it.first.equals(trimmedCurrent, ignoreCase = true) ||
                ProjectCoordinatorStore.normalizeProjectKey(it.first) == currentKey
        }
    ) {
        return base
    }
    return base + (trimmedCurrent to ProjectCoordinatorStore.projectDisplayName(trimmedCurrent))
}
