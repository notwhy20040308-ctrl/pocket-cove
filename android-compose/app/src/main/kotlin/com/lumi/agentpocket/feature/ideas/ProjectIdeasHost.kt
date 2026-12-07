package com.lumi.agentpocket

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController

internal const val IDEA_PANEL_SIDE_KEY = "idea_panel_side"
internal const val IDEA_PANEL_HEIGHT_KEY = "idea_panel_height"
internal const val EDGE_HANDLE_SIDE_LEFT = "left"
internal const val EDGE_HANDLE_SIDE_RIGHT = "right"
internal const val DEFAULT_HUB_PROJECT_KEY = "general"

internal fun resolveEdgeHandleVisible(
    hubEnabled: Boolean,
    projectPreference: Boolean?,
): Boolean = hubEnabled && projectPreference != false

internal fun resolveDrawerChoicesWithFallback(
    choices: Map<String, String>,
    fallbackLabel: String,
): Map<String, String> =
    if (choices.isNotEmpty()) choices
    else mapOf(DEFAULT_HUB_PROJECT_KEY to fallbackLabel.ifBlank { DEFAULT_HUB_PROJECT_KEY })

internal fun parseEdgeHandleLeft(raw: String?, defaultLeft: Boolean = false): Boolean = when (raw?.trim()?.lowercase()) {
    EDGE_HANDLE_SIDE_LEFT -> true
    EDGE_HANDLE_SIDE_RIGHT -> false
    else -> defaultLeft
}

internal fun encodeEdgeHandleSide(left: Boolean): String =
    if (left) EDGE_HANDLE_SIDE_LEFT else EDGE_HANDLE_SIDE_RIGHT

internal data class HubDrawerScrollPosition(val index: Int = 0, val offset: Int = 0)

internal fun List<String>.restoreDrawerProject(available: Set<String>, fallback: String): String =
    firstOrNull(available::contains) ?: fallback

internal class IdeaPanelPreferences(
    private val read: (String, String) -> String,
    private val write: (String, String) -> Unit
) {
    constructor(store: PocketStore) : this(store::get, store::put)

    private val enabled = mutableStateMapOf<String, Boolean>()
    fun preference(project: String): Boolean? = enabled[project] ?: when (read("idea_panel_enabled:$project", "")) {
        "1" -> true
        "0" -> false
        else -> null
    }
    fun isEnabled(project: String) = preference(project) != false
    fun setEnabled(project: String, value: Boolean) {
        write("idea_panel_enabled:$project", if (value) "1" else "0")
        enabled[project] = value
    }
    fun recentProjects(sessionId: String): List<String> = listOf(
        read("hub_sidebar_project:$sessionId", ""),
        read("hub_sidebar_recent_project", "")
    ).filter(String::isNotBlank).distinct()

    fun saveProject(sessionId: String, project: String) {
        write("hub_sidebar_project:$sessionId", project)
        write("hub_sidebar_recent_project", project)
    }

    fun lastTab(sessionId: String = ""): HubDrawerTab {
        val local = read("hub_sidebar_session_tab:$sessionId", "")
        val global = read("hub_sidebar_last_tab", "")
        return HubDrawerTab.fromStored(local)
            ?: HubDrawerTab.fromStored(global)
            ?: HubDrawerTab.Issues
    }

    fun saveLastTab(tab: HubDrawerTab, sessionId: String = "") {
        write("hub_sidebar_last_tab", tab.storeValue)
        if (sessionId.isNotEmpty()) write("hub_sidebar_session_tab:$sessionId", tab.storeValue)
    }

    fun searchExpanded(sessionId: String) = read("hub_sidebar_search:$sessionId", "") == "1"

    fun saveSearchExpanded(sessionId: String, expanded: Boolean) =
        write("hub_sidebar_search:$sessionId", if (expanded) "1" else "0")

    private fun draftKey(sessionId: String, project: String) =
        "hub_sidebar_capture_draft:${sessionId.length}:$sessionId:$project"

    fun captureDraft(sessionId: String, project: String): String = read(draftKey(sessionId, project), "")

    fun saveCaptureDraft(sessionId: String, project: String, draft: String) =
        write(draftKey(sessionId, project), draft)

    private fun scrollKey(sessionId: String, project: String, tab: HubDrawerTab) =
        "hub_sidebar_scroll:${sessionId.length}:$sessionId:${tab.storeValue}:$project"

    fun scrollPosition(sessionId: String, project: String, tab: HubDrawerTab): HubDrawerScrollPosition {
        val value = read(scrollKey(sessionId, project, tab), "")
        val index = value.substringBefore(',').toIntOrNull()
        val offset = value.substringAfter(',', "").toIntOrNull()
        if (index == null || offset == null || index < 0 || offset < 0) return HubDrawerScrollPosition()
        return HubDrawerScrollPosition(index, offset)
    }

    fun saveScrollPosition(sessionId: String, project: String, tab: HubDrawerTab, position: HubDrawerScrollPosition) {
        val key = scrollKey(sessionId, project, tab)
        val value = "${position.index},${position.offset}"
        if (read(key, "") != value) write(key, value)
    }

    fun left(default: Boolean) = parseEdgeHandleLeft(read(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(default)), default)
    fun height() = read(IDEA_PANEL_HEIGHT_KEY, "").toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: .55f
    fun setSide(left: Boolean) {
        write(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(left))
    }
    fun place(left: Boolean, height: Float) {
        write(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(left))
        write(IDEA_PANEL_HEIGHT_KEY, height.toString())
    }
    fun placementHintSeen(): Boolean = read("idea_panel_placement_hint_seen", "") == "1"
    fun markPlacementHintSeen() = write("idea_panel_placement_hint_seen", "1")
}

internal class ProjectIdeasHost(
    val continuity: ChatContinuity,
    val hub: BacklogModels.ProjectHubState,
    val prefs: IdeaPanelPreferences,
    val projectNames: Map<String, String>,
    val refresh: () -> Unit,
    val createIdea: ((project: String, title: String, notes: String, tags: String) -> Unit)? = null,
    val openFullHub: (project: String, tab: Int) -> Unit,
    val onOpenHub: (projectKey: String) -> Unit = { projectKey -> openFullHub(projectKey, HubPage.Overview.tabIndex) },
    val onSelectEdgeHandleSide: ((Boolean) -> Unit)? = null,
) {
    private val knownProjects by lazy { hub.drawerProjectKeys() }

    fun key(raw: String, fallbackName: String = "") = hubDrawerProjectKey(raw, projectNames, knownProjects, fallbackName)

    fun preferenceProjectKey(raw: String, fallbackName: String = ""): String =
        key(raw, fallbackName) ?: DEFAULT_HUB_PROJECT_KEY

    fun handlePreference(raw: String, fallbackName: String = ""): Boolean? {
        val project = key(raw, fallbackName) ?: return prefs.preference(DEFAULT_HUB_PROJECT_KEY)
        val legacyName = projectNames[raw.trim().lowercase()].orEmpty().ifBlank { fallbackName }.ifBlank { raw }
        return prefs.preference(project) ?: prefs.preference(ProjectCoordinatorStore.normalizeProjectKey(legacyName))
    }

    fun choices(sessionProject: String?, sessionName: String): Map<String, String> = buildMap {
        fun add(raw: String, name: String = "") {
            val key = key(raw, name) ?: return
            val label = drawerProjectDisplayName(key, name)
            if (label.isNotBlank() && key !in this) put(key, label)
        }
        if (sessionProject != null) add(sessionProject, sessionName)
        projectNames.forEach { (id, name) -> add(id, name) }
        hub.ideas.forEach { add(it.project) }
        hub.issues.forEach { add(it.project) }
        hub.batches.forEach { add(it.project) }
        hub.missions.forEach { add(it.project) }
    }
}
internal val LocalProjectIdeas = compositionLocalOf<ProjectIdeasHost?> { null }

internal fun supportsBuiltInProjectIdeas(channel: ReleaseChannel, hostVersionCode: Long): Boolean =
    hostVersionCode >= 0L

private fun BacklogModels.ProjectHubState.drawerProjectKeys(): Set<String> = sequenceOf(
    ideas.asSequence().map { it.project }, issues.asSequence().map { it.project },
    batches.asSequence().map { it.project }, missions.asSequence().map { it.project }
).flatten().filter(String::isNotBlank).distinct().map(ProjectCoordinatorStore::normalizeProjectKey).toSet()

internal fun hubDrawerProjectKey(
    raw: String, names: Map<String, String>, knownProjects: Set<String>, fallbackName: String = ""
): String? {
    val id = raw.trim().lowercase()
    if (id.isEmpty() || id == "default" || id == "general") return null
    val direct = ProjectCoordinatorStore.normalizeProjectKey(raw)
    if (direct in knownProjects || ProjectCoordinatorStore.projectDisplayName(direct) != direct) return direct
    val name = names[id].orEmpty().ifBlank { fallbackName }.ifBlank { raw }
    return ProjectCoordinatorStore.normalizeProjectKey(name)
}

internal fun AgentPocketUiState.hubForDrawerProject(project: String): BacklogModels.ProjectHubState {
    val names = projects.associate { it.id.lowercase() to it.name }
    val knownProjects = projectHub.drawerProjectKeys()
    val projectKeys = mutableMapOf<String, String?>()
    return projectHub.forDrawerProject(project) { raw ->
        if (raw !in projectKeys) projectKeys[raw] = hubDrawerProjectKey(raw, names, knownProjects)
        projectKeys[raw]
    }
}

@Composable
internal fun rememberProjectIdeasHost(
    store: PocketStore,
    state: AgentPocketUiState,
    continuity: ChatContinuity,
    refresh: () -> Unit,
    createIdea: ((project: String, title: String, notes: String, tags: String) -> Unit)? = null,
    openFullHub: (project: String, tab: Int) -> Unit,
    onOpenHub: (projectKey: String) -> Unit = { projectKey -> openFullHub(projectKey, HubPage.Overview.tabIndex) },
    onSelectEdgeHandleSide: ((Boolean) -> Unit)? = null,
): ProjectIdeasHost? = rememberProjectIdeasHost(
    store = store,
    releaseChannel = state.releaseChannel,
    currentVersionCode = state.appUpdate.currentVersionCode,
    projects = state.projects,
    projectHub = state.projectHub,
    continuity = continuity,
    refresh = refresh,
    createIdea = createIdea,
    openFullHub = openFullHub,
    onOpenHub = onOpenHub,
    onSelectEdgeHandleSide = onSelectEdgeHandleSide,
)

@Composable
internal fun rememberProjectIdeasHost(
    store: PocketStore,
    releaseChannel: ReleaseChannel,
    currentVersionCode: Long,
    projects: List<TimelineModel.ProjectGroup>,
    projectHub: BacklogModels.ProjectHubState,
    continuity: ChatContinuity,
    refresh: () -> Unit,
    createIdea: ((project: String, title: String, notes: String, tags: String) -> Unit)? = null,
    openFullHub: (project: String, tab: Int) -> Unit,
    onOpenHub: (projectKey: String) -> Unit = { projectKey -> openFullHub(projectKey, HubPage.Overview.tabIndex) },
    onSelectEdgeHandleSide: ((Boolean) -> Unit)? = null,
): ProjectIdeasHost? {
    if (!supportsBuiltInProjectIdeas(releaseChannel, currentVersionCode)) return null
    val prefs = remember(store) { IdeaPanelPreferences(store) }
    val names = remember(projects) { projects.associate { it.id.lowercase() to it.name } }
    return ProjectIdeasHost(continuity, projectHub, prefs, names, refresh, createIdea, openFullHub, onOpenHub, onSelectEdgeHandleSide)
}

@Composable
internal fun ProjectIdeaHubMenu(project: String, night: Boolean, palette: String) {
    val hubEnabled = LocalEngineeringHubController.current.enabled
    val host = LocalProjectIdeas.current ?: return
    val candidates = (listOfNotNull(host.key(project)) + host.hub.ideas.mapNotNull { host.key(it.project) })
        .distinct()
        .ifEmpty { listOf(DEFAULT_HUB_PROJECT_KEY) }
    var menu by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = { choosing = false; menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.hub_menu_cd_more_ideas)) }
        AdaptiveDropdownMenu(expanded = menu, onDismissRequest = { menu = false }, night = night, palette = palette) {
            if (!choosing && candidates.size > 1) {
                AdaptiveDropdownMenuItem(stringResource(R.string.hub_menu_chat_edge_sidebar), { choosing = true })
            } else candidates.forEach { key ->
                val visible = resolveEdgeHandleVisible(hubEnabled, host.prefs.preference(key))
                val action = stringResource(if (visible) R.string.hub_menu_hide_edge_tab else R.string.hub_menu_show_edge_tab)
                AdaptiveDropdownMenuItem(if (candidates.size == 1) action else "${ProjectCoordinatorStore.projectDisplayName(key)} · $action", {
                    host.prefs.setEnabled(key, !visible); menu = false
                })
            }
        }
    }
}

@Composable
internal fun ProjectIdeaChatMenu(session: SessionProjection, dismiss: () -> Unit) {
    val hubEnabled = LocalEngineeringHubController.current.enabled
    val host = LocalProjectIdeas.current ?: return
    val project = host.key(session.projectId, session.projectName)
    val choices = host.choices(session.projectId, session.projectName)
    val targetProject = project ?: choices.keys.firstOrNull() ?: DEFAULT_HUB_PROJECT_KEY
    if (hubEnabled) {
        AdaptiveDropdownMenuItem(
            label = stringResource(R.string.hub_menu_new_idea),
            onClick = {
                dismiss()
                host.continuity.ideaPanelRequested.value = true
            },
            leadingIcon = { tint ->
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.5.dp)
                )
            }
        )
        AdaptiveDropdownMenuItem(
            label = stringResource(R.string.hub_menu_open_hub),
            onClick = {
                dismiss()
                host.onOpenHub(targetProject)
            },
            leadingIcon = { tint ->
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.5.dp)
                )
            }
        )
        val prefProject = host.preferenceProjectKey(session.projectId, session.projectName)
        val handleVisible = resolveEdgeHandleVisible(
            hubEnabled = true,
            projectPreference = host.handlePreference(session.projectId, session.projectName),
        )
        AdaptiveDropdownMenuItem(
            label = stringResource(if (handleVisible) R.string.hub_menu_hide_edge_tab else R.string.hub_menu_show_edge_tab),
            onClick = {
                host.prefs.setEnabled(prefProject, !handleVisible)
                dismiss()
            },
            leadingIcon = { tint ->
                Icon(
                    imageVector = if (handleVisible) Icons.Rounded.Close else Icons.Rounded.Add,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.5.dp)
                )
            }
        )
    }
    if (project == null) {
        val actions = LocalProjectActions.current ?: return
        var choosing by remember { mutableStateOf(false) }
        if (actions.available && actions.choices.isNotEmpty()) {
            if (!choosing) {
                AdaptiveDropdownMenuItem(
                    label = stringResource(R.string.hub_menu_assign_chat_project),
                    onClick = { choosing = true },
                    leadingIcon = { tint ->
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(16.5.dp)
                        )
                    }
                )
            } else {
                actions.choices.filter { it.id.isNotBlank() }.forEach { p ->
                    AdaptiveDropdownMenuItem(p.name, { dismiss(); actions.change(session.id, "set", p.id) })
                }
            }
        }
    }
}
