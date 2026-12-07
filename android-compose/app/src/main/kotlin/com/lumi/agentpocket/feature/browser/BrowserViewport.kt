package com.lumi.agentpocket

import org.json.JSONObject
import java.net.URI

data class BrowserAction(val action: String, val at: java.time.Instant)

data class BrowserViewport(
    val sessionId: String,
    val frameSeq: Long,
    val title: String,
    val domain: String,
    val action: String,
    val snapshot: Boolean,
    val updatedAt: String,
    val timeline: List<BrowserAction> = emptyList()
) {
    companion object {
        fun read(sessionId: String, data: JSONObject): BrowserViewport? {
            if (data.optString("sessionId") != sessionId || !data.optBoolean("active")) return null
            val seq = data.optLong("frameSeq")
            if (seq <= 0) return null
            val source = data.optString("sourceKind")
            if (source !in setOf("extension_frame", "artifact_snapshot", "cdp_screencast")) return null
            val url = runCatching { URI(data.optString("pageUrlRedacted")) }.getOrNull() ?: return null
            if (url.scheme != "https" || url.host == null || url.rawUserInfo != null ||
                url.rawQuery != null || url.rawFragment != null || !url.path.isNullOrEmpty()) return null
            val events = data.optJSONArray("timeline")
            val timeline = buildList {
                for (i in 0 until minOf(events?.length() ?: 0, 6)) {
                    val entry = events?.optJSONObject(i) ?: continue
                    val at = runCatching { java.time.Instant.parse(entry.optString("at")) }.getOrNull() ?: continue
                    add(BrowserAction(entry.optString("action"), at))
                }
            }
            return BrowserViewport(sessionId, seq, data.optString("pageTitle").take(80), url.host,
                data.optString("lastAction"), source == "artifact_snapshot", data.optString("updatedAt"), timeline)
        }
    }
}
