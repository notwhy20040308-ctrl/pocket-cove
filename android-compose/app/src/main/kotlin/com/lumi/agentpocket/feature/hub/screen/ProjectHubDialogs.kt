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

    if (modals.showCreateIssue) {
        QuickCaptureIssueSheet(
            draft = hub.issueDraft,
            store = store,
            night = night,
            palette = palette,
            onUpdateDraft = actions.onUpdateIssueDraft,
            onClearDraft = actions.onClearIssueDraft,
            onAttachmentUploaded = actions.onAppendIssueDraftAttachment,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { project, title, desc, severity, module, evidenceRef, notifyCoordinator ->
                modals.showCreateIssue = false
                actions.onCreateIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)
            },
            onDismiss = { modals.showCreateIssue = false }
        )
    }

    if (modals.showCreateIdea) {
        QuickCaptureIdeaSheet(
            draft = hub.ideaDraft,
            store = store,
            night = night,
            palette = palette,
            onUpdateDraft = actions.onUpdateIdeaDraft,
            onClearDraft = actions.onClearIdeaDraft,
            onAttachmentUploaded = actions.onAppendIdeaDraftAttachment,
            onUploadAttachment = actions.onUploadIssueAttachment,
            onPreviewAttachment = { modals.previewAttachment = it },
            onSubmit = { project, title, notes, tags ->
                modals.showCreateIdea = false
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

    modals.coordinatorPickerProject?.let { targetProject ->
        val currentBoundId = ProjectCoordinatorStore.resolveCoordinator(
            projectId = targetProject,
            bindings = modals.coordinatorBindings,
            sessions = state.sessions,
            missions = effectiveMissions
        )?.sessionId
        val activePending = modals.pendingHandoff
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
                modals.coordinatorBindings = ProjectCoordinatorStore.save(store, targetProject, sid, title)
                modals.coordinatorPickerProject = null
                val handoff = modals.pendingHandoff
                modals.pendingHandoff = null
                when (handoff) {
                    is PendingCoordinatorHandoff.Issue -> actions.onDiscussIssue(handoff.issue)
                    is PendingCoordinatorHandoff.Idea -> actions.onDiscussIdea(handoff.idea)
                    null -> Unit
                }
            },
            onClearBinding = if (modals.coordinatorBindings.containsKey(ProjectCoordinatorStore.normalizeProjectKey(targetProject))) {
                {
                    modals.coordinatorBindings = ProjectCoordinatorStore.clear(store, targetProject)
                    modals.coordinatorPickerProject = null
                    modals.pendingHandoff = null
                }
            } else {
                null
            },
            onDismiss = {
                modals.coordinatorPickerProject = null
                modals.pendingHandoff = null
            }
        )
    }
}
