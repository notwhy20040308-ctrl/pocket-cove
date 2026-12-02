package com.lumi.agentpocket

import org.json.JSONObject

/** Metadata retained when reading signed layouts from earlier hosts. */
abstract class ChatEdgeSlot(val slotName: String)

internal interface EdgePanelSource {
    val slotName: String
    val source: String
    val allowedActions: Set<String>
    fun bind(descriptor: JSONObject, actions: Set<String>, defaultLeft: Boolean): ChatEdgeSlot?
}

internal object ChatEdgeSlots {
    const val COMPONENT = "edgePanel.v1"
    private val sources: List<EdgePanelSource> = listOf(ProjectIdeasSource)

    fun decode(layout: JSONObject?, registered: Set<String>): List<ChatEdgeSlot> {
        if (COMPONENT.lowercase() !in registered) return emptyList()
        val extensions = layout?.optJSONObject("extensions") ?: return emptyList()
        return sources.mapNotNull { provider ->
            val spec = extensions.optJSONObject(provider.slotName) ?: return@mapNotNull null
            if (spec.opt("enabled") != true || spec.optString("component") != COMPONENT ||
                spec.optString("source") != provider.source) return@mapNotNull null
            val entries = spec.optJSONArray("actions") ?: return@mapNotNull null
            val actions = (0 until entries.length()).map { entries.optString(it) }.toSet()
            if (actions.isEmpty() || !provider.allowedActions.containsAll(actions)) return@mapNotNull null
            val side = spec.optString("defaultSide", "right")
            if (side != "left" && side != "right") return@mapNotNull null
            provider.bind(spec, actions, side == "left")
        }
    }
}
