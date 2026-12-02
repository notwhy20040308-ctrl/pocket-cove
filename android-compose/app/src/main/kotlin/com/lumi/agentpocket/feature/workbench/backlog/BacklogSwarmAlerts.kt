package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogModels.SwarmAlertItem
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object BacklogSwarmAlerts {
    fun parseSwarmAlerts(root: JSONObject): List<SwarmAlertItem> {
        val arr = root.optJSONArray("alerts") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val payload = o.optJSONObject("payload")
                val id = optStr(o, "alert_id", optStr(o, "alertId", optStr(o, "id", "alert-$i")))
                val kind = optStr(o, "kind")
                val title = optStr(o, "title")
                    .ifBlank { payload?.let { optStr(it, "title") }.orEmpty() }
                    .ifBlank { kind.ifBlank { "蜂群告警" } }
                val detail = optStr(o, "detail")
                    .ifBlank { payload?.let { optStr(it, "detail") }.orEmpty() }
                    .ifBlank { payload?.let { optStr(it, "message") }.orEmpty() }
                    .ifBlank { payload?.let { optStr(it, "reason") }.orEmpty() }
                add(
                    SwarmAlertItem(
                        alertId = id,
                        kind = kind,
                        severity = optStr(o, "severity", "warn").lowercase(Locale.ROOT),
                        changeId = optStr(o, "change_id", optStr(o, "changeId")),
                        sessionKey = optStr(o, "session_key", optStr(o, "sessionKey")),
                        title = title,
                        detail = detail,
                        createdAt = optStr(o, "created_at", optStr(o, "createdAt")),
                        acked = o.optBoolean("acked", false)
                    )
                )
            }
        }
    }

    fun parseSwarmAlertsCursor(root: JSONObject): String? {
        val raw = when {
            root.has("next_cursor") && !root.isNull("next_cursor") -> root.opt("next_cursor")?.toString()?.trim()
            root.has("nextCursor") && !root.isNull("nextCursor") -> root.opt("nextCursor")?.toString()?.trim()
            else -> null
        }
        return raw?.takeIf { it.isNotEmpty() && it != "null" }
    }

    fun swarmAlertToJson(item: SwarmAlertItem): JSONObject = JSONObject().apply {
        put("alert_id", item.alertId)
        put("kind", item.kind)
        put("severity", item.severity)
        put("change_id", item.changeId)
        put("session_key", item.sessionKey)
        put("title", item.title)
        put("detail", item.detail)
        put("created_at", item.createdAt)
        put("acked", item.acked)
    }

    fun mergeSwarmAlerts(
        existing: List<SwarmAlertItem>,
        incoming: List<SwarmAlertItem>,
        maxSize: Int = 200
    ): List<SwarmAlertItem> {
        val byId = LinkedHashMap<String, SwarmAlertItem>()
        for (item in existing) {
            if (item.alertId.isNotBlank()) byId[item.alertId] = item
        }
        for (item in incoming) {
            if (item.alertId.isNotBlank()) byId[item.alertId] = item
        }
        return byId.values
            .sortedWith(
                compareByDescending<SwarmAlertItem> { it.createdAt }
                    .thenByDescending { it.alertId }
            )
            .take(maxSize.coerceAtLeast(1))
    }

    fun kindLabel(kind: String): String = when (kind.trim().lowercase(Locale.ROOT)) {
        "pending_approval" -> "等待审批"
        "stalled" -> "进度停滞"
        "budget_warning" -> "预算预警"
        "budget_exceeded" -> "预算熔断"
        "session_lost" -> "会话失联"
        else -> kind.ifBlank { "蜂群提醒" }
    }
}
