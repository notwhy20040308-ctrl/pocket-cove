package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class PocketProjectHubActions(
    private val appContext: Context,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val backlog: BacklogController,
    private val offlineDemoEntitySeq: AtomicInteger,
    private val showToast: (String) -> Unit,
) {
    fun refreshProjectHub(silent: Boolean = false) {
        if (state.value.offlineDemoMode) {
            val nowMs = System.currentTimeMillis()
            state.update { st ->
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
        backlog.refreshAll(silent)
    }

    fun refreshProjectHubIfStale(minIntervalMs: Long = 3_000L, silent: Boolean = true) {
        if (state.value.offlineDemoMode) return
        backlog.refreshIfStale(minIntervalMs = minIntervalMs, silent = silent)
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
        if (state.value.offlineDemoMode) {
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
            state.update { st ->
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
        backlog.createIssue(project, title, desc, severity, module, evidenceRef, notifyCoordinator)
    }

    fun updateIssueStatus(issueId: String, nextStatus: String) {
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            state.update { st ->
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
        backlog.updateIssueStatus(issueId, nextStatus)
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
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            state.update { st ->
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
        backlog.updateIssue(issueId, title, desc, severity, module, status, evidenceRef)
    }

    fun createIdea(project: String, title: String, notes: String, tags: String) {
        if (state.value.offlineDemoMode) {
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
            state.update { st ->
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
        backlog.createIdea(project, title, notes, tags)
    }

    fun updateIdeaStatus(ideaId: String, nextStatus: String) {
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            state.update { st ->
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
        backlog.updateIdeaStatus(ideaId, nextStatus)
    }

    fun updateIdea(ideaId: String, title: String, notes: String, tags: String, status: String) {
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            val parsedTags = tags.split(',', ' ', '，', ';').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
            state.update { st ->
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
        backlog.updateIdea(ideaId, title, notes, tags, status)
    }

    fun promoteIdeaToIssue(idea: BacklogModels.IdeaItem) {
        if (state.value.offlineDemoMode) {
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
            state.update { st ->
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
        backlog.promoteIdeaToIssue(idea)
    }

    fun settleMission(missionId: String, memberIds: List<String>? = null, archiveSession: Boolean = false) {
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            var settledCount = 0
            state.update { st ->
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
        backlog.settleMission(missionId, memberIds, archiveSession)
    }

    fun haltMission(missionId: String, memberIds: List<String>, mode: String = "pause", reason: String = "手机端操作急停") {
        if (state.value.offlineDemoMode) {
            val nowIso = PocketModels.nowIsoUtc()
            val targetSet = memberIds.toSet()
            state.update { st ->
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
        backlog.haltMission(missionId, memberIds, mode, reason)
    }
}
