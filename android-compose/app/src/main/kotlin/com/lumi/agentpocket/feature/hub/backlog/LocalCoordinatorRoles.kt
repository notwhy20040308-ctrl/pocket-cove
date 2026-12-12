package com.lumi.agentpocket

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun manageLocalRoles(registry: ProjectCoordinators, pending: Boolean) =
    registry == ProjectCoordinators.Local && !pending

internal fun List<NamedCoordinator>.acceptsRole(id: String?, name: String): Boolean =
    name.isNotBlank() && (id == null || any { it.id == id }) &&
        none { it.id != id && it.name.equals(name.trim(), ignoreCase = true) }

internal data class NamedCoordinator(
    val id: String,
    val name: String,
    val duty: String,
    val sessionId: String,
    val title: String,
    val revision: Long = 0,
)

/** The backing store already belongs to exactly one paired PC. The existing primary is kept separately. */
internal class LocalCoordinatorRoles(
    private val backing: ProjectCoordinatorBacking,
    projectId: String,
) {
    private val key = "project_named_contacts_v1:" + ProjectCoordinatorStore.normalizeProjectKey(projectId)

    fun read(): List<NamedCoordinator> {
        val rows = JSONArray(backing.get(key, "[]"))
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            NamedCoordinator(
                row.getString("id"), row.getString("name"), row.optString("duty"),
                row.getString("sessionId"), row.optString("title"),
            )
        }
    }

    private fun write(roles: List<NamedCoordinator>): List<NamedCoordinator> {
        val rows = JSONArray()
        roles.forEach { role ->
            rows.put(JSONObject().put("id", role.id).put("name", role.name).put("duty", role.duty)
                .put("sessionId", role.sessionId).put("title", role.title))
        }
        backing.put(key, rows.toString())
        return roles
    }

    fun canAssign(id: String?, name: String, roles: List<NamedCoordinator> = read()): Boolean =
        roles.acceptsRole(id, name)

    fun assign(id: String?, name: String, duty: String, sessionId: String, title: String): List<NamedCoordinator> {
        val roles = read()
        require(canAssign(id, name, roles) && sessionId.isNotBlank())
        val next = NamedCoordinator(
            id ?: UUID.randomUUID().toString(), name.trim(), duty.trim(), sessionId, title.trim().ifBlank { sessionId },
        )
        return write(if (id == null) roles + next else roles.map { if (it.id == id) next else it })
    }

    fun remove(id: String) = write(read().filterNot { it.id == id })
}
