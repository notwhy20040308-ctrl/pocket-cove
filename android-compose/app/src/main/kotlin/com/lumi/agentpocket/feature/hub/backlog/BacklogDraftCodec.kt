package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogModels.IdeaDraft
import com.lumi.agentpocket.BacklogModels.IssueDraft
import com.lumi.agentpocket.BacklogModels.IssueDraftAttachment
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object BacklogDraftCodec {
    private fun encodeDraftAttachments(attachments: List<IssueDraftAttachment>): JSONArray = JSONArray().apply {
        val seen = HashSet<String>()
        attachments.forEach { att ->
            val sid = att.serverId.trim()
            if (sid.isNotEmpty() && seen.add(sid)) {
                put(JSONObject().apply {
                    put("serverId", sid)
                    put("name", att.name)
                    put("mimeType", att.mimeType)
                    put("size", att.size)
                    put("isImage", att.isImage)
                })
            }
        }
    }

    private fun parseDraftAttachments(arr: JSONArray?): List<IssueDraftAttachment> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val serverId = optStr(item, "serverId")
                if (serverId.isEmpty() || !seen.add(serverId)) continue
                add(
                    IssueDraftAttachment(
                        serverId = serverId,
                        name = item.optString("name", serverId).ifBlank { serverId },
                        mimeType = item.optString("mimeType", "application/octet-stream")
                            .ifBlank { "application/octet-stream" },
                        size = item.optLong("size", 0L).coerceAtLeast(0L),
                        isImage = item.optBoolean("isImage", false)
                    )
                )
            }
        }
    }

    fun issueDraftToJson(draft: IssueDraft): JSONObject = JSONObject().apply {
        put("project", draft.project.ifBlank { "agent-pocket" })
        put("title", draft.title)
        put("description", draft.description)
        put("severity", draft.severity.ifBlank { "p1" })
        put("module", draft.module)
        put("notify_coordinator", draft.notifyCoordinator)
        if (draft.attachments.isNotEmpty()) {
            put("attachments", encodeDraftAttachments(draft.attachments))
        }
    }

    fun parseIssueDraft(obj: JSONObject?): IssueDraft {
        if (obj == null) return IssueDraft()
        val attachments = parseDraftAttachments(obj.optJSONArray("attachments"))
        val rawSeverity = optStr(obj, "severity", "p1").lowercase(Locale.ROOT)
        val severity = if (rawSeverity in setOf("p0", "p1", "p2")) rawSeverity else "p1"
        return IssueDraft(
            project = optStr(obj, "project", "agent-pocket").ifBlank { "agent-pocket" },
            title = if (obj.isNull("title")) "" else obj.optString("title", ""),
            description = if (obj.isNull("description")) "" else obj.optString("description", ""),
            severity = severity,
            module = if (obj.isNull("module")) "" else obj.optString("module", ""),
            attachments = attachments,
            notifyCoordinator = BacklogJson.optBoolNullable(obj, "notify_coordinator", "notifyCoordinator") ?: false
        )
    }

    fun ideaDraftToJson(draft: IdeaDraft): JSONObject = JSONObject().apply {
        put("project", draft.project.ifBlank { "agent-pocket" })
        put("title", draft.title)
        put("notes", draft.notes)
        put("tags", draft.tags)
        if (draft.attachments.isNotEmpty()) {
            put("attachments", encodeDraftAttachments(draft.attachments))
        }
    }

    fun parseIdeaDraft(obj: JSONObject?): IdeaDraft {
        if (obj == null) return IdeaDraft()
        return IdeaDraft(
            project = optStr(obj, "project", "agent-pocket").ifBlank { "agent-pocket" },
            title = if (obj.isNull("title")) "" else obj.optString("title", ""),
            notes = if (obj.isNull("notes")) "" else obj.optString("notes", ""),
            tags = if (obj.isNull("tags")) "" else obj.optString("tags", ""),
            attachments = parseDraftAttachments(obj.optJSONArray("attachments"))
        )
    }
}
