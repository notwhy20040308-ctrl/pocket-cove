package com.lumi.agentpocket

import org.json.JSONObject

internal data class ProjectIdeasExtension(
    val actions: Set<String>,
    val defaultLeft: Boolean,
    val groupOrder: List<String>
) : ChatEdgeSlot("projectIdeas")

internal object ProjectIdeasSource : EdgePanelSource {
    override val slotName = "projectIdeas"
    override val source = "project.ideas"
    override val allowedActions = setOf("copy", "insertDraft")
    private val groups = listOf("advancing", "pending", "delivered")

    override fun bind(descriptor: JSONObject, actions: Set<String>, defaultLeft: Boolean): ProjectIdeasExtension? {
        val order = descriptor.optJSONArray("groupOrder")?.let { array ->
            (0 until array.length()).map { array.optString(it) }
        } ?: groups
        if (order.size != groups.size || order.toSet() != groups.toSet()) return null
        return ProjectIdeasExtension(actions, defaultLeft, order)
    }
}
