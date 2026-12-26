package com.lumi.agentpocket

import java.util.Locale

internal data class HubProjectScopeOption(
    val key: String,
    val submitName: String,
    val label: String,
    val activeIssues: Int = 0,
    val activeIdeas: Int = 0,
    val hasPendingAcceptance: Boolean = false,
    val isRegisteredCoordinator: Boolean = false,
)

/**
 * Pure JVM-testable project scope filtering, canonical alias normalization, and last-project
 * persistence for the full Engineering Hub sheet.
 */
internal object HubProjectScopeStore {
    const val STORAGE_KEY = "hub_last_selected_project_v1"
    const val ALL_PROJECTS_SENTINEL = "__all__"

    private val ignoredGenericKeys = setOf("default", "general")

    fun readRawSavedValue(backing: ProjectCoordinatorBacking): String =
        backing.get(STORAGE_KEY, "").trim()

    fun readRawSavedValue(store: PocketStore): String =
        readRawSavedValue(PocketStoreCoordinatorBacking(store))

    fun readSavedScope(
        backing: ProjectCoordinatorBacking,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
    ): String? {
        val raw = readRawSavedValue(backing)
        if (raw.isEmpty() || raw == ALL_PROJECTS_SENTINEL) return null
        return resolveCanonicalKey(raw, coordinators)
    }

    fun readSavedScope(
        store: PocketStore,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
    ): String? = readSavedScope(PocketStoreCoordinatorBacking(store), coordinators)

    fun saveScope(
        backing: ProjectCoordinatorBacking,
        projectKey: String?,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
    ) {
        val canonical = resolveCanonicalKey(projectKey, coordinators)
        backing.put(STORAGE_KEY, canonical ?: ALL_PROJECTS_SENTINEL)
    }

    fun saveScope(
        store: PocketStore,
        projectKey: String?,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
    ) = saveScope(PocketStoreCoordinatorBacking(store), projectKey, coordinators)

    fun resolveCanonicalKey(
        raw: String?,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
        projectNames: Map<String, String> = emptyMap(),
    ): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in ignoredGenericKeys) return null
        val direct = coordinators.canonicalKey(trimmed)
        if (direct in ignoredGenericKeys) return null
        if (coordinators.hasRegisteredProject(direct) ||
            ProjectCoordinatorStore.projectDisplayName(direct) != direct
        ) {
            return direct
        }
        val mappedName = projectNames[lower]?.trim().orEmpty()
        if (mappedName.isNotEmpty()) {
            val mappedKey = coordinators.canonicalKey(mappedName)
            if (mappedKey !in ignoredGenericKeys) return mappedKey
        }
        return direct
    }

    fun resolveInitialScope(
        explicitProject: String?,
        rawSavedValue: String,
        availableKeys: Set<String>,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
        projectNames: Map<String, String> = emptyMap(),
        allowUnlisted: Boolean = false,
    ): String? {
        val explicitKey = resolveCanonicalKey(explicitProject, coordinators, projectNames)
        if (explicitKey != null) return explicitKey

        val saved = rawSavedValue.trim()
        if (saved.isEmpty() || saved == ALL_PROJECTS_SENTINEL) return null
        val savedKey = resolveCanonicalKey(saved, coordinators, projectNames) ?: return null
        if (allowUnlisted || availableKeys.isEmpty() || savedKey in availableKeys) {
            return savedKey
        }
        return null
    }

    fun buildScopeOptions(
        rawHub: BacklogModels.ProjectHubState,
        projects: List<TimelineModel.ProjectGroup>,
        sessions: List<PocketModels.SessionItem>,
    ): List<HubProjectScopeOption> {
        val coordinators = rawHub.coordinators
        val projectNames = buildProjectNameMap(projects)
        val submitNames = LinkedHashMap<String, String>()
        val labels = LinkedHashMap<String, String>()
        val registeredSet = LinkedHashSet<String>()
        val activeIssueCounts = HashMap<String, Int>()
        val activeIdeaCounts = HashMap<String, Int>()
        val totalBacklogCounts = HashMap<String, Int>()
        val pendingAcceptanceSet = HashSet<String>()

        fun register(rawId: String?, rawLabel: String? = null, isRegistered: Boolean = false) {
            val key = resolveCanonicalKey(rawId, coordinators, projectNames) ?: return
            if (isRegistered) registeredSet.add(key)
            val canonicalRaw = coordinators.canonicalRawName(key)
            if (!submitNames.containsKey(key)) {
                submitNames[key] = canonicalRaw
                    ?: rawId?.trim()?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') }
                    ?: ProjectCoordinatorStore.projectDisplayName(key)
            }
            val preferredLabel = resolvePreferredLabel(key, canonicalRaw, rawLabel)
            val existing = labels[key]
            if (existing == null || (existing.equals(key, ignoreCase = false) && !preferredLabel.equals(key, ignoreCase = false))) {
                labels[key] = preferredLabel
            }
        }

        // 1. Registered APM projects (appear even with 0 issues, e.g., DreamBubble / ContestStudio).
        if (coordinators is ProjectCoordinators.Registered) {
            if (coordinators.canonicalProjects.isNotEmpty()) {
                coordinators.canonicalProjects.forEach { (_, rawName) ->
                    register(rawName, rawLabel = null, isRegistered = true)
                }
            } else {
                coordinators.contacts.keys.forEach { key ->
                    register(key, rawLabel = null, isRegistered = true)
                }
            }
        }

        // 2. Projects appearing in APM issues / ideas / batches / missions.
        rawHub.issues.forEach { issue ->
            register(issue.project)
            val key = resolveCanonicalKey(issue.project, coordinators, projectNames) ?: return@forEach
            totalBacklogCounts[key] = (totalBacklogCounts[key] ?: 0) + 1
            if (issue.isActiveWork()) {
                activeIssueCounts[key] = (activeIssueCounts[key] ?: 0) + 1
                if (issue.isPendingAcceptance()) pendingAcceptanceSet.add(key)
            }
        }
        rawHub.ideas.forEach { idea ->
            register(idea.project)
            val key = resolveCanonicalKey(idea.project, coordinators, projectNames) ?: return@forEach
            totalBacklogCounts[key] = (totalBacklogCounts[key] ?: 0) + 1
            if (idea.isActiveIdea()) {
                activeIdeaCounts[key] = (activeIdeaCounts[key] ?: 0) + 1
                if (idea.isPendingAcceptance()) pendingAcceptanceSet.add(key)
            }
        }
        rawHub.batches.forEach { batch ->
            register(batch.project)
            val key = resolveCanonicalKey(batch.project, coordinators, projectNames) ?: return@forEach
            totalBacklogCounts[key] = (totalBacklogCounts[key] ?: 0) + 1
        }
        rawHub.missions.forEach { mission ->
            register(mission.project)
            val key = resolveCanonicalKey(mission.project, coordinators, projectNames) ?: return@forEach
            totalBacklogCounts[key] = (totalBacklogCounts[key] ?: 0) + 1
        }
        rawHub.collabTopics.forEach { topic ->
            register(topic.project)
            val key = resolveCanonicalKey(topic.project, coordinators, projectNames) ?: return@forEach
            totalBacklogCounts[key] = (totalBacklogCounts[key] ?: 0) + 1
        }

        // 3. Gateway workspace directory projects (/api/workbench/projects).
        projects.forEach { group ->
            val rawId = group.id?.trim().orEmpty()
            val rawName = group.name?.trim().orEmpty()
            if (rawId.isNotEmpty() || rawName.isNotEmpty()) {
                register(rawId.ifEmpty { rawName }, rawLabel = rawName.ifEmpty { null })
            }
        }

        // 4. Active non-fixture sessions.
        sessions.forEach { session ->
            val sid = session.id.orEmpty()
            if (sid.startsWith("fixture:")) return@forEach
            register(session.projectId, rawLabel = session.projectName)
        }

        // 5. Baseline fallbacks if completely empty (e.g. cold offline state).
        if (submitNames.isEmpty()) {
            register("agent-pocket", "AgentPocket")
            register("AIProjectManager", "APM")
        }

        val orderedKeys = submitNames.keys.toList()
        val indexByKey = orderedKeys.withIndex().associate { it.value to it.index }
        return orderedKeys
            .map { key ->
                HubProjectScopeOption(
                    key = key,
                    submitName = submitNames[key] ?: key,
                    label = labels[key] ?: ProjectCoordinatorStore.projectDisplayName(key),
                    activeIssues = activeIssueCounts[key] ?: 0,
                    activeIdeas = activeIdeaCounts[key] ?: 0,
                    hasPendingAcceptance = key in pendingAcceptanceSet,
                    isRegisteredCoordinator = key in registeredSet,
                )
            }
            .sortedWith(
                compareByDescending<HubProjectScopeOption> { it.activeIssues > 0 }
                    .thenByDescending { it.activeIssues }
                    .thenByDescending { it.isRegisteredCoordinator }
                    .thenByDescending { (totalBacklogCounts[it.key] ?: 0) > 0 }
                    .thenByDescending { it.activeIdeas }
                    .thenBy { indexByKey[it.key] ?: Int.MAX_VALUE }
            )
    }

    fun filterHubForScope(
        rawHub: BacklogModels.ProjectHubState,
        selectedProjectKey: String?,
        projects: List<TimelineModel.ProjectGroup> = emptyList(),
    ): BacklogModels.ProjectHubState {
        val target = resolveCanonicalKey(selectedProjectKey, rawHub.coordinators, buildProjectNameMap(projects))
            ?: return rawHub
        val projectNames = buildProjectNameMap(projects)
        val cache = HashMap<String, String?>()
        return rawHub.forDrawerProject(target) { raw ->
            cache.getOrPut(raw) { resolveCanonicalKey(raw, rawHub.coordinators, projectNames) }
        }
    }

    fun resolveSubmitProjectName(
        selectedProjectKey: String?,
        options: List<HubProjectScopeOption>,
        coordinators: ProjectCoordinators = ProjectCoordinators.Local,
    ): String? {
        val key = resolveCanonicalKey(selectedProjectKey, coordinators) ?: return null
        return options.firstOrNull { it.key == key }?.submitName
            ?: coordinators.canonicalRawName(key)
            ?: ProjectCoordinatorStore.projectDisplayName(key)
    }

    fun toComposerProjectChoices(options: List<HubProjectScopeOption>): List<Pair<String, String>> =
        options.map { it.submitName to it.label }

    private fun buildProjectNameMap(projects: List<TimelineModel.ProjectGroup>): Map<String, String> =
        projects.mapNotNull { group ->
            val id = group.id?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val name = group.name?.trim().orEmpty()
            if (id.isNotEmpty() && name.isNotEmpty()) id to name else null
        }.toMap()

    private fun resolvePreferredLabel(
        key: String,
        canonicalRaw: String?,
        rawLabel: String?,
    ): String {
        val standard = ProjectCoordinatorStore.projectDisplayName(canonicalRaw ?: key)
        if (!standard.equals(key, ignoreCase = false)) return standard
        val cleanLabel = rawLabel?.trim().orEmpty()
        if (cleanLabel.isNotEmpty() && !cleanLabel.equals("default", ignoreCase = true) && !cleanLabel.equals("general", ignoreCase = true)) {
            return cleanLabel
        }
        return standard
    }
}
