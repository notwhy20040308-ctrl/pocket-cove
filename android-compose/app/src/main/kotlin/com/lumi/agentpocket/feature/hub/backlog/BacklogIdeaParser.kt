package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogJson.optNullableStr
import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogModels.IdeaItem
import com.lumi.agentpocket.BacklogModels.IdeaStage
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object BacklogIdeaParser {
    private val windowsPathRegex = Regex("""[A-Za-z]:[/\\][^\s，,。；;、\]）)]+""")

    private val unixSystemPathRegex = Regex("""(?<!\w)/(?:Users|home|var|etc|opt|tmp|mnt|srv|root)/[^\s，,。；;、\]）)]+""")

    private val pathLabelPrefixRegex = Regex(
        """^(?:权威看板文档|看板文档|参考文档|设计文档|文档路径|本地路径|本地文件|文件路径|源码路径|所在路径|文档|路径|文件|目录|位置|source|file|path|doc)\s*[:：]\s*""",
        RegexOption.IGNORE_CASE
    )

    private val markdownBulletPrefixRegex = Regex("""^(?:[-*•>]+|\d+[.)]|#+)\s+""")

    /**
     * Pure UI preview sanitizer for collapsed Idea rows:
     * filters out noisy local filesystem paths (e.g. "权威看板文档：/workspace/docs/...") while leaving full notes
     * intact for the expanded body view.
     */
    fun cleanIdeaPreviewSummary(cleanNotes: String, attachmentCount: Int = 0): String {
        val fallback = if (attachmentCount > 0) "附 $attachmentCount 个附件" else ""
        if (cleanNotes.isBlank()) return fallback
        val lines = cleanNotes.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
        if (lines.isEmpty()) return fallback

        fun stripMarkdown(line: String): String =
            line.replace(markdownBulletPrefixRegex, "").trim()

        fun containsLocalPath(line: String): Boolean =
            windowsPathRegex.containsMatchIn(line) || unixSystemPathRegex.containsMatchIn(line)

        fun sanitizeLine(line: String): String {
            var s = stripMarkdown(line)
            s = s.replace(pathLabelPrefixRegex, "")
            s = s.replace(windowsPathRegex, "")
            s = s.replace(unixSystemPathRegex, "")
            s = s.replace(pathLabelPrefixRegex, "")
            s = s.replace(Regex("""^[\s—–\-|:：·•，,。；;/\\]+"""), "")
            s = s.replace(Regex("""[\s—–\-|:：·•]+$"""), "")
            s = s.replace(Regex("""\s{2,}"""), " ")
            return s.trim()
        }

        val cleanFirst = lines.firstOrNull { !containsLocalPath(it) }?.let { stripMarkdown(it) }
        if (!cleanFirst.isNullOrBlank()) return cleanFirst

        for (line in lines) {
            val sanitized = sanitizeLine(line)
            if (sanitized.isNotBlank()) return sanitized
        }
        return fallback
    }

    // A parked idea lives in the archive and can still retain its linked issue.
    fun ideaSimpleStage(idea: IdeaItem): IdeaStage? = when (idea.status.trim().lowercase(Locale.ROOT)) {
        "parked" -> null
        "shipped" -> IdeaStage.Delivered
        "planned", BacklogModels.PENDING_ACCEPTANCE -> IdeaStage.Advancing
        else -> if (idea.promotedTo.isNullOrBlank()) IdeaStage.Pending else IdeaStage.Advancing
    }

    fun parsePendingIdeaStatusUpdates(root: JSONObject): Map<String, String> {
        val obj = root.optJSONObject("pending_idea_status_updates")
            ?: root.optJSONObject("pendingIdeaStatusUpdates")
            ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next().trim()
            val v = optStr(obj, k).lowercase(Locale.ROOT)
            if (k.isNotEmpty() && v.isNotEmpty()) {
                out[k] = v
            }
        }
        return out
    }

    fun pendingIdeaStatusUpdatesToJson(updates: Map<String, String>): JSONObject = JSONObject().apply {
        for ((k, v) in updates) {
            val cleanK = k.trim()
            val cleanV = v.trim().lowercase(Locale.ROOT)
            if (cleanK.isNotEmpty() && cleanV.isNotEmpty()) {
                put(cleanK, cleanV)
            }
        }
    }

    fun applyPendingIdeaStatusOverlay(
        ideas: List<IdeaItem>,
        pendingStatusUpdates: Map<String, String>
    ): List<IdeaItem> {
        if (pendingStatusUpdates.isEmpty()) return ideas
        return ideas.map { idea ->
            val pendingStatus = pendingStatusUpdates[idea.id]?.trim()?.lowercase(Locale.ROOT)
            if (!pendingStatus.isNullOrEmpty() && !idea.status.equals(pendingStatus, ignoreCase = true)) {
                idea.copy(status = pendingStatus)
            } else {
                idea
            }
        }
    }

    fun parseIdea(obj: JSONObject): IdeaItem? {
        val id = optStr(obj, "id")
        val title = optStr(obj, "title")
        if (id.isEmpty() || title.isEmpty()) return null
        val tagsArr = obj.optJSONArray("tags")
        val tags = buildList {
            if (tagsArr != null) {
                for (i in 0 until tagsArr.length()) {
                    val t = tagsArr.optString(i, "").trim()
                    if (t.isNotEmpty()) add(t)
                }
            }
        }
        return IdeaItem(
            id = id,
            project = optStr(obj, "project", "agent-pocket"),
            title = title,
            notes = optStr(obj, "notes"),
            tags = tags,
            status = optStr(obj, "status", "inbox").lowercase(Locale.ROOT),
            promotedTo = optNullableStr(obj, "promoted_to") ?: optNullableStr(obj, "promotedTo"),
            sourceRef = optNullableStr(obj, "source_ref") ?: optNullableStr(obj, "sourceRef"),
            createdAt = optStr(obj, "created_at", optStr(obj, "createdAt")),
            updatedAt = optStr(obj, "updated_at", optStr(obj, "updatedAt")),
            localPending = obj.optBoolean("localPending", false),
            originalText = optNullableStr(obj, "originalText") ?: optNullableStr(obj, "original_text"),
            operationId = optNullableStr(obj, "operation_id") ?: optNullableStr(obj, "operationId")
        )
    }

    fun ideaToJson(item: IdeaItem): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("project", item.project)
        put("title", item.title)
        put("notes", item.notes)
        item.originalText?.let { put("originalText", it) }
        put("tags", JSONArray(item.tags))
        put("status", item.status)
        if (item.promotedTo != null) put("promoted_to", item.promotedTo)
        if (item.sourceRef != null) put("source_ref", item.sourceRef)
        put("created_at", item.createdAt)
        put("updated_at", item.updatedAt)
        put("localPending", item.localPending)
        if (!item.operationId.isNullOrBlank()) put("operation_id", item.operationId)
    }

    fun parseIdeas(root: JSONObject): List<IdeaItem> {
        val arr = root.optJSONArray("items") ?: root.optJSONArray("ideas") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { parseIdea(it)?.let(::add) }
            }
        }
    }

    fun filterIdeas(ideas: List<IdeaItem>, filter: String): List<IdeaItem> {
        val filtered = when (filter) {
            "active" -> ideas.filter { it.isActiveIdea() }
            BacklogModels.PENDING_ACCEPTANCE -> ideas.filter { it.isPendingAcceptance() }
            "inbox", "exploring", "planned", "parked", "shipped" -> ideas.filter { it.status.equals(filter, ignoreCase = true) }
            else -> ideas
        }
        return filtered.sortedByDescending { it.updatedAt.ifBlank { it.createdAt } }
    }

    fun statusLabel(status: String): String = when (status.trim().lowercase(Locale.ROOT)) {
        "inbox" -> "灵感箱"
        "exploring" -> "探索中"
        "planned" -> "已排期"
        "shipped" -> "已上线"
        BacklogModels.PENDING_ACCEPTANCE -> BacklogModels.PENDING_ACCEPTANCE_LABEL
        "parked" -> "已搁置"
        else -> status
    }
}
