package com.lumi.agentpocket

import org.json.JSONObject

sealed class ProjectCoordinators {
    data object Local : ProjectCoordinators()
    data object Unavailable : ProjectCoordinators()
    internal data class Registered(
        val contacts: Map<String, ProjectCoordinatorBinding>,
        val directories: Map<String, ApmRoleDirectory> = emptyMap(),
        val canonicalAliases: Map<String, String> = emptyMap(),
        val canonicalProjects: Map<String, String> = emptyMap(),
    ) : ProjectCoordinators()

    internal fun canonicalKey(raw: String?): String {
        val normalized = ProjectCoordinatorStore.normalizeProjectKey(raw)
        return (this as? Registered)?.canonicalAliases?.get(normalized) ?: normalized
    }

    internal fun canonicalRawName(projectKey: String): String? {
        if (projectKey.isBlank()) return null
        val reg = this as? Registered ?: return null
        val key = canonicalKey(projectKey)
        return reg.canonicalProjects[key]
    }

    internal fun hasRegisteredProject(projectKey: String): Boolean {
        if (projectKey.isBlank()) return false
        val reg = this as? Registered ?: return false
        val key = canonicalKey(projectKey)
        return key in reg.canonicalProjects || key in reg.contacts || key in reg.directories
    }

    internal fun registeredProjectEntries(): List<Pair<String, String>> {
        val reg = this as? Registered ?: return emptyList()
        if (reg.canonicalProjects.isNotEmpty()) {
            return reg.canonicalProjects.entries.map { (key, rawName) ->
                key to ProjectCoordinatorStore.projectDisplayName(rawName)
            }
        }
        return reg.contacts.keys.distinct().map { key ->
            key to ProjectCoordinatorStore.projectDisplayName(key)
        }
    }

    internal fun directoryFor(project: String): ApmRoleDirectory? =
        if (project.isBlank()) null else (this as? Registered)?.directories?.get(canonicalKey(project))

    companion object {
        fun parse(response: JSONObject): ProjectCoordinators {
            val provider = response.optJSONObject("workbench")?.optString("provider")
            if (provider == "local-workspace") return Local
            if (provider != "apm") return Unavailable
            val registry = response.optJSONObject("coordinators") ?: return Unavailable
            if (!registry.optBoolean("available")) return Unavailable
            val rows = registry.optJSONArray("items") ?: return Unavailable
            val contacts = mutableMapOf<String, ProjectCoordinatorBinding?>()
            val directories = mutableMapOf<String, ApmRoleDirectory>()
            val canonicalProjects = LinkedHashMap<String, String>()
            val canonicalAliases = mutableMapOf<String, String?>()
            val seen = mutableSetOf<String>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val sessionId = (row.opt("sessionId") as? String).orEmpty().trim()
                val project = (row.opt("project") as? String).orEmpty().trim()
                val aliases = row.optJSONArray("aliases")
                val canonicalKey = project.takeIf { it.isNotBlank() }?.let(ProjectCoordinatorStore::normalizeProjectKey)
                if (canonicalKey != null && !canonicalProjects.containsKey(canonicalKey)) {
                    canonicalProjects[canonicalKey] = project
                }
                val keys = buildSet {
                    if (canonicalKey != null) add(canonicalKey)
                    if (aliases != null) for (i in 0 until aliases.length()) {
                        val alias = aliases.opt(i) as? String ?: continue
                        if (alias.isNotBlank()) add(ProjectCoordinatorStore.normalizeProjectKey(alias))
                    }
                }
                val directory = ApmRoleDirectory.parse(project, sessionId, row)
                for (key in keys) {
                    if (canonicalKey != null) {
                        canonicalAliases[key] = if (key in canonicalAliases && canonicalAliases[key] != canonicalKey) {
                            null
                        } else {
                            canonicalKey
                        }
                    }
                    if (!seen.add(key)) directories.remove(key)
                    else if (directory != null) directories[key] = directory
                    if (sessionId.isBlank()) continue
                    contacts[key] = if (key in contacts && contacts[key]?.sessionId != sessionId) {
                        null
                    } else {
                        ProjectCoordinatorBinding(key, sessionId, row.optString("label"))
                    }
                }
            }
            val cleanAliases = canonicalAliases.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
            return Registered(
                contacts = contacts.values.filterNotNull().associateBy { it.projectId },
                directories = directories,
                canonicalAliases = cleanAliases,
                canonicalProjects = canonicalProjects,
            )
        }
    }
}
