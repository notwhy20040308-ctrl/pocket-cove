package com.lumi.agentpocket

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class ApmRoleDirectory(
    val project: String,
    val gatewayId: String,
    val primary: ProjectCoordinatorBinding,
    val roles: List<NamedCoordinator>,
) {
    fun stillEditing(id: String?, revision: Long): Boolean =
        if (id == null) revision == 0L else roles.any { it.id == id && it.revision == revision }

    private fun command(action: String, current: NamedCoordinator?): JSONObject {
        require(current == null || current in roles)
        return JSONObject().put("action", action).put("project", project).put("gatewayId", gatewayId)
            .put("id", current?.id ?: UUID.randomUUID().toString()).put("revision", current?.revision ?: 0L)
    }

    fun change(current: NamedCoordinator?, name: String, duty: String, sessionId: String, title: String) =
        command("assign", current).put("name", name.trim()).put("duty", duty.trim())
            .put("sessionId", sessionId).put("title", title)

    fun remove(current: NamedCoordinator) = command("remove", current)

    fun refreshed(registry: ProjectCoordinators, alias: String): ApmRoleDirectory {
        val next = requireNotNull(registry.directoryFor(alias))
        require(next.project == project && next.gatewayId == gatewayId)
        return next
    }

    fun updated(response: JSONObject): ApmRoleDirectory {
        require(response.optBoolean("ok"))
        return copy(roles = parseRoles(response.getJSONArray("roles"), gatewayId))
    }

    companion object {
        fun parse(project: String, sessionId: String, row: JSONObject): ApmRoleDirectory? {
            val gateway = row.opt("roleGatewayId") as? String ?: return null
            val roles = row.optJSONArray("roles") ?: return null
            if (gateway.isBlank() || project.isBlank() || sessionId.isBlank()) return null
            val label = (row.opt("label") as? String).orEmpty().ifBlank { sessionId }
            val primary = ProjectCoordinatorBinding(project, sessionId, label)
            return runCatching { ApmRoleDirectory(project, gateway, primary, parseRoles(roles, gateway)) }.getOrNull()
        }

        private fun parseRoles(rows: JSONArray, gateway: String): List<NamedCoordinator> {
            val ids = mutableSetOf<String>()
            return List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                require(row.opt("gatewayId") == gateway)
                val id = row.get("id") as String
                val name = row.get("name") as String
                val session = row.get("sessionId") as String
                val revision = row.get("revision")
                require(revision is Int || revision is Long)
                require(row.getLong("revision") > 0 && id.isNotBlank() && ids.add(id))
                require(name.isNotBlank() && session.isNotBlank())
                NamedCoordinator(id, name, row.get("duty") as String, session, row.get("title") as String, row.getLong("revision"))
            }
        }
    }
}
