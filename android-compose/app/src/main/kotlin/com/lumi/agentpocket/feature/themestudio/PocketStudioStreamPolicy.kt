package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject

private fun StreamPolicy.fields(): Map<String, Enum<*>> = mapOf(
    "form" to form,
    "density" to density,
    "process" to process,
    "grouping" to grouping,
    "metadata" to metadata,
    "actions" to actions,
    "rhythm" to rhythm
)

private val streamPolicyValues = mapOf(
    "form" to StreamPolicy.Form.entries,
    "density" to StreamPolicy.Density.entries,
    "process" to StreamPolicy.Process.entries,
    "grouping" to StreamPolicy.Grouping.entries,
    "metadata" to StreamPolicy.Metadata.entries,
    "actions" to StreamPolicy.Actions.entries,
    "rhythm" to StreamPolicy.Rhythm.entries
)

internal val studioStreamPolicyChoices: String =
    streamPolicyValues.entries.joinToString("\n") { (key, values) ->
        "$key = " + values.joinToString(" | ") { it.name.lowercase() }
    }

internal fun JSONObject.writeStudioStreamPolicy(original: StreamPolicy, edited: StreamPolicy) {
    if (original == edited) return

    val policy = if (declaresStudioStreamPolicy()) optJSONObject("streamPolicy") ?: JSONObject() else JSONObject()
    val previous = original.fields()
    val defaults = StreamPolicy.Native.fields()
    for ((key, value) in edited.fields()) {
        if (value == previous.getValue(key)) continue
        if (value == defaults.getValue(key)) policy.remove(key)
        else policy.put(key, value.name.lowercase())
    }
    if (policy.length() == 0) {
        remove("streamPolicy")
        return
    }

    val host = optJSONObject("host") ?: JSONObject().also { put("host", it) }
    if (!host.has("abi")) host.put("abi", PocketPackCapabilities.HOST_ABI)
    val required = host.optJSONArray("required")
    val optional = host.optJSONArray("optional")
    if (!required.declaresStreamPolicy() && !optional.declaresStreamPolicy()) {
        host.put("optional", (optional ?: JSONArray()).put(StreamPolicy.CAPABILITY))
    }
    put("streamPolicy", policy)
}

internal fun JSONObject.declaresStudioStreamPolicy(): Boolean {
    val host = optJSONObject("host")
    return host?.optJSONArray("required").declaresStreamPolicy() || host?.optJSONArray("optional").declaresStreamPolicy()
}

private fun JSONArray?.declaresStreamPolicy(): Boolean =
    this != null && (0 until length()).any { opt(it) == StreamPolicy.CAPABILITY }
