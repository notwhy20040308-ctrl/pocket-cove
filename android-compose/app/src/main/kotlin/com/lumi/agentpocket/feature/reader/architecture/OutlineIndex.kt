package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.SessionCapabilities.OutlineAnchor
import org.json.JSONArray

internal fun outlinePreview(raw: String): String {
    val plain = formatPreviewMarkdown(raw.take(1600), Color.Unspecified, Color.Unspecified, Color.Unspecified).text
    return PocketModels.truncate(plain, 160)
}

/**
 * Distilled outline headline parts separating machine-injected metadata prefixes
 * (e.g. `[来自手机 AgentPocket · P-Q7]`, `【P-Q7 · ISS-142】`) from the actual user question.
 */
internal data class OutlineTitleParts(
    val badge: String?,
    val title: String
)

private val LEADING_BRACKET_TAG_REGEX = Regex("""^(?:\[([^\[\]\n]{1,64})]|【([^【】\n]{1,64})】)\s*""")
private val SHORT_CODE_REGEX = Regex("""\b(?:P-[A-Za-z0-9]{1,8}|(?!(?:UTF|SHA|ISO|HTTP|ERR|RFC)-)[A-Z]{2,6}[0-9]?-\d+|#[0-9]{1,5})\b""")
private val MOBILE_BOILERPLATE_REGEX = Regex("""^(?:来自手机(?:\s*AgentPocket)?|AgentPocket|系统消息|转发自[^\s·]+)\s*[·:：\-–—|]*\s*""", RegexOption.IGNORE_CASE)
private val MESSAGE_HEADER_REGEX = Regex("""^\[Message]\s+[^\n]*?\bcontent=\s*""", RegexOption.IGNORE_CASE)
private val LEADING_LIST_OR_HEADING_REGEX = Regex("""^(?:#{1,6}\s+|[-*•>]\s+|\d+[.、)]\s+)+""")
private val REPLY_FILLER_PREFIX_REGEX = Regex("""^(?:好的|收到|明白|没问题|了解|行|OK|好)[，,。！!：:\s]+""", RegexOption.IGNORE_CASE)

/**
 * Pure title distiller for Session Outline v2:
 * - Strips leading machine/relay bracket prefixes (`[来自手机 AgentPocket · P-Q7]`, `【P-Q7 · ISS-142】`, etc.)
 *   into a compact deduplicated micro-badge (at most 2 short codes like `P-Q7 · ISS-142`).
 * - Promotes the user's real question/request to the primary headline (`title`), removing markdown/list noise.
 * - Falls back cleanly to the cleaned original text so `title` is never blank.
 */
internal fun distillOutlineTitle(raw: String): OutlineTitleParts {
    val normalized = outlinePreview(raw).replace(Regex("""\s+"""), " ").trim()
    if (normalized.isEmpty()) return OutlineTitleParts(badge = null, title = "提问")

    var rest = MESSAGE_HEADER_REGEX.replaceFirst(normalized, "").trim()
    val extractedCodes = LinkedHashSet<String>()
    val fallbackTags = LinkedHashSet<String>()

    var guard = 0
    while (guard < 4) {
        val m = LEADING_BRACKET_TAG_REGEX.find(rest) ?: break
        val inner = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
        val after = rest.substring(m.range.last + 1).trimStart(' ', ':', '：', '-', '–', '—', '·')
        val codes = SHORT_CODE_REGEX.findAll(inner).map { it.value.uppercase() }.toList()
        val isMetaPrefix = codes.isNotEmpty() ||
            MOBILE_BOILERPLATE_REGEX.containsMatchIn(inner) ||
            inner.length <= 24
        if (!isMetaPrefix || after.isBlank()) break

        if (codes.isNotEmpty()) {
            extractedCodes.addAll(codes)
        } else {
            val cleanedTag = MOBILE_BOILERPLATE_REGEX.replaceFirst(inner, "").trim()
            if (cleanedTag.isNotEmpty() && cleanedTag.length <= 16) {
                fallbackTags.add(cleanedTag)
            }
        }
        rest = after
        guard++
    }

    val cleanedTitle = LEADING_LIST_OR_HEADING_REGEX.replaceFirst(rest, "").trim()
    val finalTitle = if (cleanedTitle.isNotEmpty()) {
        PocketModels.truncate(cleanedTitle, 110)
    } else {
        PocketModels.truncate(normalized, 110)
    }
    val badge = when {
        extractedCodes.isNotEmpty() -> extractedCodes.take(2).joinToString(" · ")
        fallbackTags.isNotEmpty() -> fallbackTags.first()
        else -> null
    }
    return OutlineTitleParts(badge = badge, title = finalTitle)
}

/**
 * Compacts an assistant reply excerpt for the quiet secondary meta row (`HH:mm · 回复精简落点`).
 */
internal fun distillOutlineReply(raw: String): String {
    if (raw.isBlank()) return ""
    val preview = outlinePreview(raw).replace(Regex("""\s+"""), " ").trim()
    if (preview.isEmpty()) return ""
    val stripped = REPLY_FILLER_PREFIX_REGEX.replaceFirst(preview, "").trim().ifEmpty { preview }
    return PocketModels.truncate(stripped, 68)
}

private fun failedMessage(role: String, status: String?, body: String?): Boolean =
    (status == "error" || status == "rejected") && (role != "assistant" || body.isNullOrBlank())

internal class OutlineIndex(
    val entries: List<OutlineAnchor>,
    private val owners: Map<String, String>
) {
    fun currentId(messageId: String?): String? =
        entries.firstOrNull { it.messageId == messageId }?.messageId ?: owners[messageId]

    fun filter(query: String): List<OutlineAnchor> {
        val needle = query.trim()
        if (needle.isEmpty()) return entries
        return entries.filter { row ->
            val parts = distillOutlineTitle(row.snippet)
            row.snippet.contains(needle, ignoreCase = true) ||
                parts.title.contains(needle, ignoreCase = true) ||
                (parts.badge?.contains(needle, ignoreCase = true) == true) ||
                row.reply.contains(needle, ignoreCase = true)
        }
    }

    companion object {
        fun openingIndex(rows: List<OutlineAnchor>, current: String?, olderRow: Boolean): Int {
            val index = rows.indexOfFirst { it.messageId == current }
            return if (index < 0) 0 else (index + (if (olderRow) 1 else 0) - 1).coerceAtLeast(0)
        }

        fun readRemote(items: JSONArray?): List<OutlineAnchor> = buildList {
            var question = 0
            for (i in 0 until (items?.length() ?: 0)) {
                val item = items?.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { item.optString("messageId") }
                if (id.isBlank()) continue
                val role = item.optString("role", "user")
                if (role == "user") question = item.optInt("userTurnNumber", question + 1)
                val snippet = item.optString("snippet")
                val failed = failedMessage(role, item.optString("status"), item.optString("text", snippet))
                add(
                    OutlineAnchor(
                        messageId = id,
                        turnIndex = item.optInt("turnIndex", i),
                        listIndex = -1,
                        userTurnNumber = if (role == "user") question else 0,
                        role = role,
                        snippet = outlinePreview(snippet),
                        timeLabel = PocketModels.shortTime(item.optString("createdAt")),
                        hasAttachment = item.optBoolean("hasAttachment"),
                        isError = failed,
                        milestone = item.optString("milestone").isNotBlank()
                    )
                )
            }
        }

        /**
         * Builds a pure user-turn-based outline:
         * - Every row represents one user question turn (`#1`, `#2`, ...).
         * - Child assistant replies populate `reply` and roll up `hasAttachment` / `isError` onto their owning user turn,
         *   never splitting out redundant extra rows or filter tabs.
         * - Only if a session contains zero user turns before a failed/attachment message does it keep a graceful
         *   orphan fallback row so degenerate sessions still remain navigable.
         */
        fun build(turns: List<PocketModels.TurnNode>, remote: List<OutlineAnchor>?): OutlineIndex {
            val catalog = remote.orEmpty().distinctBy { it.messageId }
            val indexed = catalog.associateBy { it.messageId }
            val owners = mutableMapOf<String, String>()
            val replies = mutableMapOf<String, String>()
            val turnAttachments = mutableSetOf<String>()
            val turnErrors = mutableSetOf<String>()
            val loaded = mutableMapOf<String, OutlineAnchor>()
            val positions = catalog.mapIndexed { i, entry -> entry.messageId to i }.toMap()
            val firstMatch = turns.firstNotNullOfOrNull { positions[it.id] } ?: catalog.size
            var owner = catalog.subList(0, firstMatch).lastOrNull { it.role == "user" }?.messageId
            val questions = turns.filter { it.role == "user" }
            val firstKnown = questions.indexOfFirst { indexed[it.id]?.userTurnNumber?.let { n -> n > 0 } == true }
            var number = if (firstKnown < 0) catalog.count { it.role == "user" }
                else (indexed.getValue(questions[firstKnown].id).userTurnNumber - firstKnown - 1).coerceAtLeast(0)

            val keys = mutableListOf<String>()
            val between = mutableListOf<String>()
            var cursor = 0
            for ((index, node) in turns.withIndex()) {
                val known = indexed[node.id]
                positions[node.id]?.let { end ->
                    while (cursor < end) keys.add(catalog[cursor++].messageId)
                    keys.addAll(between)
                    between.clear()
                    cursor = maxOf(cursor, end + 1)
                }
                val user = node.role == "user"
                if (user) {
                    number = known?.userTurnNumber?.takeIf { it > 0 } ?: (number + 1)
                    owner = node.id
                }
                owner?.let { owners[node.id] = it }
                val failed = failedMessage(node.role, node.status, node.fullText)
                val attachment = node.hasAttachment || known?.hasAttachment == true
                if (owner != null && !user) {
                    if (attachment) turnAttachments.add(owner)
                    if (failed) turnErrors.add(owner)
                    if (node.role == "assistant" && !failed && !node.fullText.isNullOrBlank()) {
                        replies[owner] = outlinePreview(node.fullText)
                    }
                    continue
                }
                if (!user && !attachment && !failed) continue
                val title = node.fullText.orEmpty().ifBlank { known?.snippet.orEmpty() }.ifBlank {
                    node.shortLabel.orEmpty().takeUnless { it == "空消息" }.orEmpty()
                }
                loaded[node.id] = OutlineAnchor(
                    messageId = node.id,
                    turnIndex = node.turnIndex,
                    listIndex = index,
                    userTurnNumber = if (user) number else 0,
                    role = node.role,
                    snippet = outlinePreview(title),
                    timeLabel = PocketModels.shortTime(node.createdAt),
                    hasAttachment = attachment,
                    isError = failed,
                    milestone = known?.milestone == true
                )
                if (known == null) between.add(node.id) else keys.add(node.id)
            }
            val overlap = cursor > 0
            if (overlap) keys.addAll(between)
            while (cursor < catalog.size) keys.add(catalog[cursor++].messageId)
            if (!overlap) keys.addAll(between)

            // Recover reply excerpts and roll up remote attachment/error flags onto owning user turns.
            var remoteOwner: String? = null
            for (entry in catalog) {
                if (entry.role == "user") {
                    remoteOwner = entry.messageId
                } else if (remoteOwner != null) {
                    owners.putIfAbsent(entry.messageId, remoteOwner)
                    if (entry.hasAttachment) turnAttachments.add(remoteOwner)
                    if (entry.isError) turnErrors.add(remoteOwner)
                    if (entry.role == "assistant" && !entry.isError && entry.snippet.isNotBlank()) {
                        replies.putIfAbsent(remoteOwner, entry.snippet)
                    }
                }
            }

            val rows = keys.distinct().mapNotNull { id ->
                val row = loaded[id] ?: indexed.getValue(id)
                val hasOwner = owners[id]?.let { it != id } == true
                if (row.role != "user") {
                    // Only retain an orphan non-user row when no user turn owns it (degenerate failure/attachment-only chat)
                    if (hasOwner || (!row.isError && !row.hasAttachment)) return@mapNotNull null
                }
                val title = row.snippet.ifBlank {
                    when {
                        row.isError -> "消息失败"
                        row.hasAttachment -> "附件消息"
                        else -> "提问"
                    }
                }
                row.copy(
                    snippet = title,
                    hasAttachment = row.hasAttachment || (id in turnAttachments),
                    isError = row.isError || (id in turnErrors),
                    reply = replies[id].orEmpty()
                )
            }
            return OutlineIndex(rows, owners)
        }
    }
}
