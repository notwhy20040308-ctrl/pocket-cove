package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogJson.optNullableStr
import com.lumi.agentpocket.BacklogJson.optStr
import com.lumi.agentpocket.BacklogModels.IssueDraftAttachment
import com.lumi.agentpocket.BacklogModels.IssueItem
import com.lumi.agentpocket.BacklogModels.ParsedAttachmentRef
import com.lumi.agentpocket.BacklogModels.ResolvedAssignee
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

enum class HubIssueSortMode(val shortLabel: String) {
    RECENT("时间↓"),
    NUMBER_DESC("#↓");

    fun toggled(): HubIssueSortMode = when (this) {
        RECENT -> NUMBER_DESC
        NUMBER_DESC -> RECENT
    }

    companion object {
        fun fromKey(raw: String?): HubIssueSortMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: RECENT
    }
}

internal object BacklogIssueParser {
    /**
     * Maps an Issue into a simplified human-first lifecycle stage:
     * 1 = 待办, 2 = 进行中, 3 = 待验收, 4 = 已完成; 0 = 已搁置 (wontfix).
     */
    fun issueStageStep(issue: IssueItem): Pair<Int, String> {
        return when (issue.status.trim().lowercase(Locale.ROOT)) {
            "wontfix" -> 0 to "已搁置"
            "closed" -> 4 to "已完成"
            BacklogModels.PENDING_ACCEPTANCE -> 3 to BacklogModels.PENDING_ACCEPTANCE_LABEL
            "in_batch", "fixed_unverified", "verified" -> 2 to "进行中"
            else -> {
                val dispatch = issue.effectiveDispatchState()
                if (dispatch == "in_progress" || dispatch == "assigned") {
                    2 to "进行中"
                } else {
                    1 to "待办"
                }
            }
        }
    }

    /**
     * Resolves a human-readable assignee for an Issue:
     * 1) Live session displayTitle matched by assigneeSessionId
     * 2) assigneeLabel
     * 3) shortSessionTag(assigneeSessionId)
     */
    fun resolveIssueAssignee(
        issue: IssueItem,
        sessions: List<PocketModels.SessionItem>
    ): ResolvedAssignee? {
        val sid = issue.assigneeSessionId?.trim()?.takeIf { it.isNotEmpty() }
        val rawLabel = issue.assigneeLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (sid != null) {
            val matched = sessions.firstOrNull { it.id == sid }
            if (matched != null) {
                val sessionTitle = matched.displayTitle?.trim()?.takeIf { it.isNotEmpty() && it != matched.id }
                val name = sessionTitle ?: rawLabel ?: shortSessionTag(sid)
                val statusLower = matched.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val working = statusLower in setOf("running", "streaming", "working")
                return ResolvedAssignee(displayName = name, sessionId = sid, isWorking = working)
            }
            val name = rawLabel ?: shortSessionTag(sid)
            val working = issue.isActiveWork() && issue.effectiveDispatchState() == "in_progress"
            return ResolvedAssignee(displayName = name, sessionId = sid, isWorking = working)
        }
        if (rawLabel != null) {
            val working = issue.isActiveWork() && issue.effectiveDispatchState() == "in_progress"
            return ResolvedAssignee(displayName = rawLabel, sessionId = null, isWorking = working)
        }
        return null
    }

    fun shortSessionTag(sessionId: String?): String {
        val raw = sessionId?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val idx = raw.indexOf(':')
        if (idx <= 0 || idx >= raw.lastIndex) return raw.take(12)
        val platform = when (val rawPrefix = raw.substring(0, idx).lowercase(Locale.ROOT)) {
            "antigravity" -> "AGY"
            "codex" -> "Codex"
            else -> resolvePlatformLabel(rawPrefix)
        }
        val shortId = raw.substring(idx + 1).take(8)
        return "$platform · $shortId"
    }

    private val attachmentIdRegex = Regex("""att-[a-zA-Z0-9_-]{4,}""")

    private val attachmentLineRegex = Regex("""(?m)^\s*-\s+(.+?)\s*\(/api/attachments/(att-[a-zA-Z0-9_-]{4,})\)\s*$""")

    private val attachmentSectionRegex = Regex("""\n*\[附件(?:证据)?][\s\S]*$""")

    fun isImageFileName(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.ROOT)
        return lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") ||
            lower.endsWith(".png") ||
            lower.endsWith(".webp") ||
            lower.endsWith(".gif") ||
            lower.endsWith(".bmp") ||
            lower.endsWith(".heic")
    }

    fun guessMimeTypeFromName(name: String, isImage: Boolean = isImageFileName(name)): String {
        val lower = name.trim().lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".md") -> "text/plain"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            lower.endsWith(".mp4") -> "video/mp4"
            isImage -> "image/jpeg"
            else -> "application/octet-stream"
        }
    }

    fun parseAttachmentIds(evidenceRef: String?): List<String> {
        if (evidenceRef.isNullOrBlank()) return emptyList()
        return attachmentIdRegex.findAll(evidenceRef).map { it.value }.distinct().toList()
    }

    fun parseAttachmentRefsFromText(text: String?): List<ParsedAttachmentRef> {
        if (text.isNullOrBlank()) return emptyList()
        val byId = LinkedHashMap<String, ParsedAttachmentRef>()
        attachmentLineRegex.findAll(text).forEach { match ->
            val rawName = match.groupValues[1].trim()
            val id = match.groupValues[2].trim()
            if (id.isNotEmpty() && id !in byId) {
                val effectiveName = rawName.ifEmpty { id }
                byId[id] = ParsedAttachmentRef(
                    serverId = id,
                    name = effectiveName,
                    isImage = isImageFileName(effectiveName)
                )
            }
        }
        attachmentIdRegex.findAll(text).forEach { match ->
            val id = match.value
            if (id !in byId) {
                byId[id] = ParsedAttachmentRef(
                    serverId = id,
                    name = "$id.jpg",
                    isImage = true
                )
            }
        }
        return byId.values.toList()
    }

    fun stripAttachmentSection(text: String?): String {
        if (text.isNullOrBlank()) return ""
        return text.trim().replace(attachmentSectionRegex, "").trim()
    }

    fun appendAttachmentsToText(body: String, attachments: List<IssueDraftAttachment>): String {
        val cleanBody = stripAttachmentSection(body)
        val valid = attachments.filter { it.serverId.isNotBlank() }.distinctBy { it.serverId }
        if (valid.isEmpty()) return cleanBody
        return buildString {
            if (cleanBody.isNotEmpty()) {
                append(cleanBody)
                append("\n\n")
            }
            append("[附件证据]\n")
            valid.forEach { att ->
                val label = att.name.trim().ifEmpty { att.serverId }
                append("- ").append(label).append(" (/api/attachments/").append(att.serverId).append(")\n")
            }
        }.trim()
    }

    fun parseIssue(obj: JSONObject): IssueItem? {
        val id = optStr(obj, "id")
        val title = optStr(obj, "title")
        if (id.isEmpty() || title.isEmpty()) return null
        val key = optNullableStr(obj, "display_id") ?: optNullableStr(obj, "displayId") ?: id
        return IssueItem(
            id = id,
            displayId = key,
            legacyId = optNullableStr(obj, "legacy_id") ?: optNullableStr(obj, "legacyId")
                ?: id.takeIf { it.startsWith("ISS-") && it != key }.orEmpty(),
            keyPrefix = optNullableStr(obj, "key_prefix") ?: optNullableStr(obj, "keyPrefix")
                ?: key.substringBefore('-', "").uppercase(Locale.ROOT),
            issueNumber = obj.optLong("issue_number", obj.optLong("issueNumber", -1L)).takeIf { it >= 0 }
                ?: extractIssueNumber(key),
            project = optStr(obj, "project", "agent-pocket"),
            title = title,
            description = optStr(obj, "description"),
            severity = optStr(obj, "severity", "p1").lowercase(Locale.ROOT),
            module = optStr(obj, "module"),
            status = optStr(obj, "status", "open").lowercase(Locale.ROOT),
            batchId = optNullableStr(obj, "batch_id") ?: optNullableStr(obj, "batchId"),
            evidenceRef = optNullableStr(obj, "evidence_ref") ?: optNullableStr(obj, "evidenceRef"),
            sourceRef = optNullableStr(obj, "source_ref") ?: optNullableStr(obj, "sourceRef"),
            fixedCommit = optNullableStr(obj, "fixed_commit") ?: optNullableStr(obj, "fixedCommit"),
            coordinatorSessionId = optNullableStr(obj, "coordinator_session_id") ?: optNullableStr(obj, "coordinatorSessionId"),
            coordinatorLabel = optNullableStr(obj, "coordinator_label") ?: optNullableStr(obj, "coordinatorLabel"),
            assigneeSessionId = optNullableStr(obj, "assignee_session_id") ?: optNullableStr(obj, "assigneeSessionId"),
            assigneeLabel = optNullableStr(obj, "assignee_label") ?: optNullableStr(obj, "assigneeLabel") ?: optNullableStr(obj, "owner"),
            dispatchState = optStr(obj, "dispatch_state", optStr(obj, "dispatchState")),
            reopenCount = obj.optInt("reopen_count", obj.optInt("reopenCount", 0)),
            createdAt = optStr(obj, "created_at", optStr(obj, "createdAt")),
            updatedAt = optStr(obj, "updated_at", optStr(obj, "updatedAt")),
            localPending = obj.optBoolean("localPending", false),
            operationId = optNullableStr(obj, "operation_id") ?: optNullableStr(obj, "operationId"),
            notifyCoordinator = BacklogJson.optBoolNullable(obj, "notify_coordinator", "notifyCoordinator") ?: false,
            closedAt = optStr(obj, "closed_at", optStr(obj, "closedAt"))
        )
    }

    fun issueToJson(item: IssueItem): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("display_id", item.displayKey())
        put("legacy_id", item.legacyId.ifBlank { null } ?: JSONObject.NULL)
        put("key_prefix", item.effectiveKeyPrefix())
        put("issue_number", item.effectiveIssueNumber() ?: JSONObject.NULL)
        put("project", item.project)
        put("title", item.title)
        put("description", item.description)
        put("severity", item.severity)
        put("module", item.module)
        put("status", item.status)
        if (item.batchId != null) put("batch_id", item.batchId)
        if (item.evidenceRef != null) put("evidence_ref", item.evidenceRef)
        if (item.sourceRef != null) put("source_ref", item.sourceRef)
        if (item.fixedCommit != null) put("fixed_commit", item.fixedCommit)
        if (item.coordinatorSessionId != null) put("coordinator_session_id", item.coordinatorSessionId)
        if (item.coordinatorLabel != null) put("coordinator_label", item.coordinatorLabel)
        if (item.assigneeSessionId != null) put("assignee_session_id", item.assigneeSessionId)
        if (item.assigneeLabel != null) put("assignee_label", item.assigneeLabel)
        if (item.dispatchState.isNotBlank()) put("dispatch_state", item.dispatchState)
        put("reopen_count", item.reopenCount)
        put("created_at", item.createdAt)
        put("updated_at", item.updatedAt)
        if (item.closedAt.isNotBlank()) put("closed_at", item.closedAt)
        put("localPending", item.localPending)
        if (!item.operationId.isNullOrBlank()) put("operation_id", item.operationId)
        put("notify_coordinator", item.notifyCoordinator)
    }

    fun parseIssues(root: JSONObject): List<IssueItem> {
        val arr = root.optJSONArray("items") ?: root.optJSONArray("issues") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { parseIssue(it)?.let(::add) }
            }
        }
    }

    private val issueNumberRegex = Regex("""^(?:ISS-)?(\d+)$""", RegexOption.IGNORE_CASE)
    private val prefixedNumberRegex = Regex("""^[A-Za-z][A-Za-z0-9_]*-(\d+)$""")

    fun extractIssueNumber(id: String): Long? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        issueNumberRegex.matchEntire(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        return prefixedNumberRegex.matchEntire(trimmed)?.groupValues?.get(1)?.toLongOrNull()
    }

    fun compareIssueIdDesc(aId: String, bId: String): Int {
        val aNum = extractIssueNumber(aId)
        val bNum = extractIssueNumber(bId)
        return when {
            aNum != null && bNum != null -> {
                val byNum = bNum.compareTo(aNum)
                if (byNum != 0) byNum else bId.trim().compareTo(aId.trim(), ignoreCase = true)
            }
            aNum != null -> -1
            bNum != null -> 1
            else -> bId.trim().compareTo(aId.trim(), ignoreCase = true)
        }
    }

    fun effectiveIssueTimeRaw(issue: IssueItem): String =
        if (!issue.isActiveWork()) {
            issue.closedAt.ifBlank { issue.updatedAt.ifBlank { issue.createdAt } }
        } else {
            issue.updatedAt.ifBlank { issue.createdAt }
        }

    fun effectiveIssueTimeMs(issue: IssueItem): Long {
        val candidates = if (!issue.isActiveWork()) {
            listOf(issue.closedAt, issue.updatedAt, issue.createdAt)
        } else {
            listOf(issue.updatedAt, issue.createdAt)
        }
        for (raw in candidates) {
            val ms = PocketModels.parseIsoMs(raw)
            if (ms > 0L) return ms
        }
        return 0L
    }

    private fun compareIssueTimeDesc(a: IssueItem, b: IssueItem, times: MutableMap<IssueItem, Long>): Int {
        val aMs = times.getOrPut(a) { effectiveIssueTimeMs(a) }
        val bMs = times.getOrPut(b) { effectiveIssueTimeMs(b) }
        if (aMs != bMs) return bMs.compareTo(aMs)
        if (aMs == 0L) {
            val rawCmp = effectiveIssueTimeRaw(b).compareTo(effectiveIssueTimeRaw(a))
            if (rawCmp != 0) return rawCmp
        }
        return 0
    }

    fun filterAndSortIssues(
        issues: List<IssueItem>,
        filter: String,
        sortMode: HubIssueSortMode = HubIssueSortMode.RECENT
    ): List<IssueItem> {
        val filtered = when (filter) {
            "active" -> issues.filter { it.isActiveWork() }
            BacklogModels.PENDING_ACCEPTANCE -> issues.filter { it.isPendingAcceptance() }
            "p0", "p1", "p2" -> issues.filter { it.isActiveWork() && it.severity.equals(filter, ignoreCase = true) }
            "closed" -> issues.filter { !it.isActiveWork() }
            else -> issues
        }
        val times = java.util.IdentityHashMap<IssueItem, Long>()
        val comparator = when (sortMode) {
            HubIssueSortMode.NUMBER_DESC -> compareBy<IssueItem> {
                it.displayKey().removePrefix("LOCAL-").startsWith("ISS-", ignoreCase = true)
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.effectiveKeyPrefix() }
                .thenByDescending { it.effectiveIssueNumber() }
                .thenByDescending { it.id }
            HubIssueSortMode.RECENT -> Comparator<IssueItem> { a, b ->
                val byAcceptance = b.isPendingAcceptance().compareTo(a.isPendingAcceptance())
                if (byAcceptance != 0) return@Comparator byAcceptance
                val aClosed = !a.isActiveWork()
                val bClosed = !b.isActiveWork()
                if (aClosed != bClosed) return@Comparator aClosed.compareTo(bClosed)
                if (!aClosed) {
                    val bySeverity = a.severityRank().compareTo(b.severityRank())
                    if (bySeverity != 0) return@Comparator bySeverity
                }
                val byTime = compareIssueTimeDesc(a, b, times)
                if (byTime != 0) byTime else compareIssueIdDesc(a.id, b.id)
            }
        }
        return filtered.sortedWith(comparator)
    }

    fun severityRank(severity: String): Int = when (severity.trim().lowercase(Locale.ROOT)) {
        "p0" -> 0
        "p1" -> 1
        "p2" -> 2
        else -> 3
    }

    fun severityLabel(severity: String): String = when (severity.trim().lowercase(Locale.ROOT)) {
        "p0" -> "P0 阻断"
        "p1" -> "P1 常规"
        "p2" -> "P2 顺手"
        else -> severity.uppercase(Locale.ROOT)
    }

    fun shortSeverityLabel(severity: String): String = when (severity.trim().lowercase(Locale.ROOT)) {
        "p0" -> "P0"
        "p1" -> "P1"
        "p2" -> "P2"
        else -> severity.trim().uppercase(Locale.ROOT).ifBlank { "P1" }
    }

    fun statusLabel(status: String): String = when (status.trim().lowercase(Locale.ROOT)) {
        "open" -> "待办"
        "in_batch" -> "已入批次"
        "fixed_unverified" -> "进行中"
        "verified" -> "进行中"
        "closed" -> "已完成"
        BacklogModels.PENDING_ACCEPTANCE -> BacklogModels.PENDING_ACCEPTANCE_LABEL
        "wontfix" -> "已搁置"
        else -> status
    }

    fun effectiveDispatchState(issue: IssueItem): String {
        if (!issue.isActiveWork()) return "completed"
        val hasAssignee = !issue.assigneeSessionId.isNullOrBlank() || !issue.assigneeLabel.isNullOrBlank()
        val explicit = issue.dispatchState.trim().lowercase(Locale.ROOT)
        if (explicit in setOf("unassigned", "pending_pickup", "assigned", "in_progress")) {
            if (explicit in setOf("assigned", "in_progress") && !hasAssignee) {
                return "unassigned"
            }
            return explicit
        }
        return if (hasAssignee) "assigned" else "unassigned"
    }

}
