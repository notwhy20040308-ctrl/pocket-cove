package com.lumi.agentpocket

import org.json.JSONObject

internal data class HistoryRefreshPage(val messages: List<JSONObject>, val retainedOlderPage: Boolean)

/** A latest-page refresh only describes its own range; keep earlier loaded pages on proven overlap. */
internal fun historyRefreshPage(
    visible: List<JSONObject>, incoming: List<JSONObject>, hasEarlier: Boolean, sameSource: Boolean
): HistoryRefreshPage {
    if (!sameSource || visible.isEmpty()) return HistoryRefreshPage(incoming, false)
    if (incoming.isEmpty()) {
        val retained = if (hasEarlier) visible.filter(::isFormalHistoryRow) else emptyList()
        return HistoryRefreshPage(retained, retained.isNotEmpty())
    }
    val byId = visible.associateBy { it.optString("id") }
    val firstId = incoming.first().optString("id")
    val overlap = if (hasEarlier && firstId.isNotBlank()) visible.indexOfFirst { it.optString("id") == firstId } else -1
    val result = mutableListOf<JSONObject>()
    if (overlap > 0) {
        val incomingIds = incoming.mapTo(HashSet()) { it.optString("id") }
        result += visible.take(overlap).filter { isFormalHistoryRow(it) && it.optString("id") !in incomingIds }
    }
    val retainedOlder = result.isNotEmpty()
    for (item in incoming) {
        val id = item.optString("id")
        val previous = byId[id]
        val priorText = previous?.optString("text").orEmpty()
        val text = item.optString("text")
        val partial = item.optBoolean("textTruncated") || item.optString("status") == "streaming"
        if (id.isNotEmpty() && partial && previous != null && priorText.length > text.length &&
            priorText.startsWith(text) && previous.optString("role") == item.optString("role")) {
            val merged = JSONObject(item.toString()).put("text", priorText)
            if (previous.optString("status") == "final" && !previous.optBoolean("textTruncated")) {
                merged.put("status", "final").remove("textTruncated")
            }
            result += merged
        } else result += item
    }
    return HistoryRefreshPage(result, retainedOlder)
}

internal fun isFormalHistoryRow(item: JSONObject): Boolean {
    val id = item.optString("id")
    return id.isNotBlank() && !id.startsWith("pending-") && !MessageReconcile.isLocalOptimistic(
        id, item.optString("operationId", item.optString("clientOpId")), item.optString("status"), item.optString("receiptState")
    )
}
