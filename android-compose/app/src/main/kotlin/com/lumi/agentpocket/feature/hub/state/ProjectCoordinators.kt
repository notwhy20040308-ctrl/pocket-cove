package com.lumi.agentpocket

import org.json.JSONObject

sealed class ProjectCoordinators {
    data object Local : ProjectCoordinators()
    data object Unavailable : ProjectCoordinators()
    internal data class Registered(
        val contacts: Map<String, ProjectCoordinatorBinding>,
        val directories: Map<String, ApmRoleDirectory> = emptyMap(),
    ) : ProjectCoordinators()

    internal fun directoryFor(project: String): ApmRoleDirectory? =
        if (project.isBlank()) null else (this as? Registered)?.directories?.get(ProjectCoordinatorStore.normalizeProjectKey(project))

    companion object {
        fun parse(response: JSONObject): ProjectCoordinators {
            val provider = response.optJSONObject("workbench")?.optString("provider")
            if (provider == "local-workspace" || provider == "local-hub") return Local
            if (provider != "apm") return Unavailable
            val registry = response.optJSONObject("coordinators") ?: return Unavailable
            if (!registry.optBoolean("available")) return Unavailable
            val rows = registry.optJSONArray("items") ?: return Unavailable
            val contacts = mutableMapOf<String, ProjectCoordinatorBinding?>()
            val directories = mutableMapOf<String, ApmRoleDirectory>()
            val seen = mutableSetOf<String>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val sessionId = (row.opt("sessionId") as? String).orEmpty().trim()
                val project = (row.opt("project") as? String).orEmpty()
                val aliases = row.optJSONArray("aliases")
                val keys = buildSet {
                    if (project.isNotBlank()) add(ProjectCoordinatorStore.normalizeProjectKey(project))
                    if (aliases != null) for (i in 0 until aliases.length()) {
                        val alias = aliases.opt(i) as? String ?: continue
                        if (alias.isNotBlank()) add(ProjectCoordinatorStore.normalizeProjectKey(alias))
                    }
                }
                val directory = ApmRoleDirectory.parse(project, sessionId, row)
                for (key in keys) {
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
            return Registered(contacts.values.filterNotNull().associateBy { it.projectId }, directories)
        }
    }
}
